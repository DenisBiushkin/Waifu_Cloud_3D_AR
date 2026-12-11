"""Offline regression tests: python -m unittest discover -s worker -p 'test_*.py'."""
import io
import importlib.util
import json
from pathlib import Path
import struct
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import numpy as np
from PIL import Image
import trimesh

import triposr_model as pipeline


def colored_triangles(count=4):
    vertices = [[2 * i + x, y, 0] for i in range(count)
                for x, y in ((0, 0), (1, 0), (0, 1))]
    palette = np.array([[255, 0, 0, 255], [0, 255, 0, 255],
                        [0, 0, 255, 255], [255, 255, 0, 255]], dtype=np.uint8)
    colors = palette[np.arange(count) % len(palette)]
    mesh = trimesh.Trimesh(vertices=vertices, faces=np.arange(3 * count).reshape(-1, 3),
                           process=False)
    mesh.visual.vertex_colors = np.repeat(colors, 3, axis=0)
    return mesh, colors


class TextureTests(unittest.TestCase):
    def test_face_colors_survive_glb_export_and_reload(self):
        # 3 and 17 also exercise an atlas with unused cells in its last row.
        for count in (3, 4, 17):
            with self.subTest(count=count):
                source, expected = colored_triangles(count)
                generator = pipeline.TripoSrGenerator("unused")
                glb = generator._export_glb(source)
                loaded = trimesh.load(io.BytesIO(glb), file_type="glb", force="mesh", process=False)
                uv = loaded.visual.uv[loaded.faces].mean(axis=1)
                actual = trimesh.visual.color.uv_to_color(uv, loaded.visual.material.baseColorTexture)
                np.testing.assert_array_equal(actual, expected)
                length = struct.unpack_from("<I", glb, 12)[0]
                tree = json.loads(glb[20:20 + length])
                material = tree["materials"][0]["pbrMetallicRoughness"]
                self.assertEqual(material["baseColorFactor"], [1, 1, 1, 1])
                self.assertEqual(material["metallicFactor"], 0)
                texture = tree["textures"][material["baseColorTexture"]["index"]]
                self.assertEqual(tree["samplers"][texture["sampler"]]["minFilter"], 9729)
                self.assertTrue(np.isfinite(loaded.vertex_normals).all())

    def test_uv_vertices_point_to_centres_of_correct_pixels(self):
        source, _ = colored_triangles()
        source.visual.vertex_colors = np.tile(
            [[255, 0, 0, 255], [0, 255, 0, 255], [0, 0, 255, 255]], (4, 1))
        baked = pipeline._bake_flat_texture(source)
        tex = np.asarray(baked.visual.material.baseColorTexture)
        xy = baked.visual.uv.copy()
        xy[:, 1] = 1 - xy[:, 1]
        xy = xy * tex.shape[0] - 0.5
        np.testing.assert_allclose(xy, np.round(xy))
        xy = np.round(xy).astype(int)
        np.testing.assert_array_equal(tex[xy[:, 1], xy[:, 0]], source.visual.vertex_colors)

    def test_padding_extends_edge_gradient_without_corner_colour_jump(self):
        source, _ = colored_triangles(1)
        source.visual.vertex_colors = [[255, 0, 0, 255], [0, 255, 0, 255], [0, 0, 255, 255]]
        baked = pipeline._bake_flat_texture(source)
        tex = np.asarray(baked.visual.material.baseColorTexture)
        np.testing.assert_array_equal(tex[4, 4], [0, 128, 128, 255])


class PreprocessingTests(unittest.TestCase):
    def test_transparent_input_skips_rembg_session_and_saves_diagnostics(self):
        image = Image.new("RGBA", (8, 8), (255, 0, 0, 255))
        image.putpixel((0, 0), (0, 0, 0, 0))
        utils = SimpleNamespace(remove_background=lambda image, session: image,
                                resize_foreground=lambda image, ratio: image)
        with tempfile.TemporaryDirectory() as directory:
            with patch.dict(sys.modules, {"tsr.utils": utils}), \
                    patch.object(pipeline, "_background_session", side_effect=AssertionError("no rembg")):
                result = pipeline._prepare_image(image, Path(directory))
            self.assertEqual(result.mode, "RGB")
            self.assertEqual(result.getpixel((1, 1)), (255, 0, 0))
            self.assertEqual(result.getpixel((0, 0)), (127, 127, 127))
            self.assertEqual({p.name for p in Path(directory).iterdir()},
                             {"cutout.png", "mask.png", "prepared.png"})

    def test_background_failure_does_not_silently_use_original(self):
        utils = SimpleNamespace(remove_background=lambda image, session: image,
                                resize_foreground=lambda image, ratio: image)
        with patch.dict(sys.modules, {"tsr.utils": utils}), \
                patch.object(pipeline, "_background_session", side_effect=RuntimeError("missing weights")):
            with self.assertRaisesRegex(pipeline.TripoSrError, "PNG"):
                pipeline._prepare_image(Image.new("RGB", (8, 8)))

    def test_empty_alpha_is_rejected(self):
        utils = SimpleNamespace(remove_background=lambda image, session: image,
                                resize_foreground=lambda image, ratio: image)
        with patch.dict(sys.modules, {"tsr.utils": utils}):
            with self.assertRaisesRegex(pipeline.TripoSrError, "маска"):
                pipeline._prepare_image(Image.new("RGBA", (8, 8), (0, 0, 0, 0)))


class ExtractionTests(unittest.TestCase):
    @unittest.skipUnless(importlib.util.find_spec("torch") and importlib.util.find_spec("tsr"),
                         "requires installed torch and TripoSR source on PYTHONPATH")
    def test_streaming_matches_dense_reference_with_installed_mc_helper(self):
        import torch
        from tsr.models.isosurface import MarchingCubeHelper

        class Field:
            cfg = SimpleNamespace(radius=0.87)

            def __init__(self):
                self.max_batch = 0

            def query_triplane(self, decoder, positions, code):
                self.max_batch = max(self.max_batch, len(positions))
                # Asymmetric ellipsoid and position-dependent colours detect
                # axis transposition, winding and mismatched colour positions.
                density = 25 + 0.34 - (positions[:, 0:1] - 0.13) ** 2 \
                    - 1.7 * positions[:, 1:2] ** 2 - 2.3 * positions[:, 2:3] ** 2
                return {"density_act": density, "color": (positions / self.cfg.radius + 1) / 2}

        class Model:
            decoder = None

            def __init__(self):
                self.renderer = Field()

            def set_marching_cubes_resolution(self, resolution):
                self.isosurface_helper = MarchingCubeHelper(resolution)

        resolution = 24
        model = Model()
        codes = torch.zeros((1, 1))
        actual = pipeline._extract_mesh_chunked(model, codes, resolution, chunk_size=113)[0]
        self.assertLessEqual(model.renderer.max_batch, 113)
        self.assertIsNone(model.isosurface_helper._grid_vertices)

        helper = MarchingCubeHelper(resolution)
        positions = helper.grid_vertices * (2 * model.renderer.cfg.radius) - model.renderer.cfg.radius
        density = model.renderer.query_triplane(None, positions, codes[0])["density_act"]
        vertices, faces = helper(-(density - 25))
        vertices = vertices * (2 * model.renderer.cfg.radius) - model.renderer.cfg.radius
        colors = model.renderer.query_triplane(None, vertices, codes[0])["color"]
        expected = trimesh.Trimesh(vertices=vertices.numpy(), faces=faces.numpy(), vertex_colors=colors.numpy())
        np.testing.assert_allclose(actual.vertices, expected.vertices, atol=1e-6)
        np.testing.assert_array_equal(actual.faces, expected.faces)
        np.testing.assert_array_equal(actual.visual.vertex_colors, expected.visual.vertex_colors)
        self.assertAlmostEqual(actual.volume, expected.volume, places=6)


if __name__ == "__main__":
    unittest.main()
