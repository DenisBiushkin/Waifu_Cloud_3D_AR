"""Create the original demo asset. Optional authoring tool; the site needs no Python."""
import json
import math
from pathlib import Path
import struct

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parents[1] / "src/main/resources/static/assets"
PARTS = []
COLORS = {"hair": "#bc8cbf", "bang": "#d4a6d3", "skin": "#ffe0ce", "dress": "#faf4ff",
          "purple": "#7661ac", "dark": "#51406c", "pink": "#f5acb8", "gold": "#ffdc84",
          "base": "#d6c8ee", "white": "#ffffff"}


def mesh(vertices, faces, color):
    PARTS.append((np.array(vertices, dtype=float), np.array(faces, dtype=int), color))


def sphere(center, scale, color, rings=18, segments=28, tilt=0):
    vertices = []
    for row in range(rings + 1):
        theta = math.pi * row / rings
        for col in range(segments):
            phi = 2 * math.pi * col / segments
            x, y, z = np.array([math.sin(theta) * math.cos(phi), math.cos(theta),
                                math.sin(theta) * math.sin(phi)]) * scale
            vertices.append([x * math.cos(tilt) - y * math.sin(tilt) + center[0],
                             x * math.sin(tilt) + y * math.cos(tilt) + center[1], z + center[2]])
    faces = []
    for row in range(rings):
        for col in range(segments):
            a, b = row * segments + col, row * segments + (col + 1) % segments
            faces.extend([[a, b, b + segments], [a, b + segments, a + segments]])
    mesh(vertices, faces, color)


def cone(center, bottom, top, height, color, segments=48):
    vertices = []
    for y, radius in [(-height / 2, bottom), (height / 2, top)]:
        for i in range(segments):
            angle = 2 * math.pi * i / segments
            vertices.append([center[0] + radius * math.cos(angle), center[1] + y,
                             center[2] + radius * math.sin(angle)])
    vertices += [[center[0], center[1] - height / 2, center[2]],
                 [center[0], center[1] + height / 2, center[2]]]
    faces = []
    for i in range(segments):
        j = (i + 1) % segments
        faces += [[i, j, j + segments], [i, j + segments, i + segments],
                  [2 * segments, j, i], [2 * segments + 1, i + segments, j + segments]]
    mesh(vertices, [face[::-1] for face in faces], color)


def star(center, radius, color):
    vertices = [[center[0], center[1], center[2] + .035]]
    for i in range(10):
        angle = math.pi / 2 + i * math.pi / 5
        r = radius if i % 2 == 0 else radius * .46
        vertices.append([center[0] + r * math.cos(angle), center[1] + r * math.sin(angle), center[2]])
    mesh(vertices, [[0, i + 1, (i + 1) % 10 + 1] for i in range(10)], color)


def make_figure():
    cone((0, .07, 0), .59, .59, .12, "base")
    cone((0, .14, 0), .55, .53, .035, "white")
    for x in [-.16, .16]:
        sphere((x, .39, .015), (.085, .25, .09), "skin")
        sphere((x, .24, .065), (.12, .115, .17), "purple")
        sphere((x, .30, .08), (.12, .035, .12), "white")
    cone((0, .76, 0), .37, .2, .40, "dress")
    cone((0, .57, 0), .38, .36, .045, "purple")
    sphere((0, 1.02, 0), (.23, .26, .17), "dress")
    for side in [-1, 1]:
        sphere((side * .29, 1.0, .02), (.095, .23, .105), "dress", tilt=side * .36)
        sphere((side * .36, .83, .055), (.09, .09, .09), "skin")
    sphere((0, 1.2, .08), (.25, .07, .15), "purple")
    sphere((.105, 1.06, .17), (.055, .18, .035), "purple", tilt=-.20)
    star((-.01, 1.15, .235), .07, "gold")
    # Back hair, face, then separate fringe and locks.
    sphere((0, 1.60, -.075), (.47, .47, .39), "hair")
    sphere((0, 1.59, .12), (.39, .365, .29), "skin")
    for side in [-1, 1]:
        sphere((side * .39, 1.42, .02), (.125, .39, .16), "hair", tilt=side * -.1)
        sphere((side * .43, 1.14, .08), (.11, .16, .12), "bang", tilt=side * .24)
    for x, y, angle in [(-.25, 1.83, -.55), (-.10, 1.87, -.35), (.08, 1.87, .22), (.25, 1.83, .55)]:
        sphere((x, y, .30), (.115, .235, .09), "bang", tilt=angle)
    for side in [-1, 1]:
        # Small upright ear accessories.
        sphere((side * .28, 2.01, -.01), (.10, .22, .105), "hair", tilt=-side * .32)
        sphere((side * .28, 2.03, .075), (.05, .12, .025), "pink", tilt=-side * .32)
        sphere((side * .155, 1.58, .393), (.043, .061, .023), "dark")
        sphere((side * .166, 1.602, .414), (.012, .017, .008), "white", rings=8, segments=12)
        sphere((side * .245, 1.49, .358), (.057, .026, .012), "pink")
    sphere((0, 1.505, .418), (.023, .018, .018), "skin", rings=10)
    sphere((0, 1.45, .39), (.035, .012, .012), "dark", rings=10)
    star((.365, 1.79, .34), .09, "gold")
    sphere((-.41, 1.33, .17), (.045, .045, .025), "gold", rings=10)


def export_glb():
    blob = bytearray()
    document = {"asset": {"version": "2.0", "generator": "Waifu Cloud original demo asset"},
                "scene": 0, "scenes": [{"nodes": []}], "nodes": [], "meshes": [],
                "materials": [], "bufferViews": [], "accessors": []}
    materials = {}
    for name, color in COLORS.items():
        materials[name] = len(document["materials"])
        rgb = [int(color[i:i + 2], 16) / 255 for i in (1, 3, 5)]
        document["materials"].append({"name": name, "pbrMetallicRoughness": {
            "baseColorFactor": rgb + [1], "metallicFactor": 0, "roughnessFactor": .65}, "doubleSided": True})

    def accessor(array, kind, component, target, bounds=False):
        while len(blob) % 4:
            blob.append(0)
        view = len(document["bufferViews"])
        document["bufferViews"].append({"buffer": 0, "byteOffset": len(blob),
                                         "byteLength": array.nbytes, "target": target})
        blob.extend(array.tobytes())
        value = {"bufferView": view, "componentType": component, "count": len(array), "type": kind}
        if bounds:
            value.update(min=array.min(axis=0).tolist(), max=array.max(axis=0).tolist())
        document["accessors"].append(value)
        return len(document["accessors"]) - 1

    for vertices, faces, color in PARTS:
        normals = np.zeros_like(vertices)
        vectors = np.cross(vertices[faces[:, 1]] - vertices[faces[:, 0]], vertices[faces[:, 2]] - vertices[faces[:, 0]])
        for col in range(3):
            np.add.at(normals, faces[:, col], vectors)
        normals /= np.maximum(np.linalg.norm(normals, axis=1, keepdims=True), 1e-9)
        p = accessor((vertices * .09).astype("<f4"), "VEC3", 5126, 34962, True)
        n = accessor(normals.astype("<f4"), "VEC3", 5126, 34962)
        idx = accessor(faces.astype("<u4").reshape(-1), "SCALAR", 5125, 34963)
        mesh_id = len(document["meshes"])
        document["meshes"].append({"primitives": [{"attributes": {"POSITION": p, "NORMAL": n},
                                                     "indices": idx, "material": materials[color]}]})
        document["nodes"].append({"mesh": mesh_id})
        document["scenes"][0]["nodes"].append(mesh_id)
    while len(blob) % 4:
        blob.append(0)
    document["buffers"] = [{"byteLength": len(blob)}]
    encoded = json.dumps(document, separators=(",", ":")).encode()
    encoded += b" " * (-len(encoded) % 4)
    body = struct.pack("<I4s", len(encoded), b"JSON") + encoded + struct.pack("<I4s", len(blob), b"BIN\0") + blob
    (ROOT / "luna.glb").write_bytes(struct.pack("<4sII", b"glTF", 2, 12 + len(body)) + body)


def export_poster():
    size = 1400
    canvas = Image.new("RGBA", (size, size))
    shadow = Image.new("RGBA", canvas.size)
    draw = ImageDraw.Draw(shadow)
    draw.ellipse((360, 1140, 1080, 1230), fill=(65, 35, 100, 35))
    canvas.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(35)))
    camera = np.array([.18, .13, 1.0]); camera /= np.linalg.norm(camera)
    right = np.cross([0, 1, 0], camera); right /= np.linalg.norm(right)
    up = np.cross(camera, right)
    light = np.array([-.5, .8, 1]); light /= np.linalg.norm(light)
    polygons = []
    for vertices, faces, name in PARTS:
        rgb = np.array([int(COLORS[name][i:i + 2], 16) for i in (1, 3, 5)])
        screen = np.column_stack((vertices @ right, vertices @ up))
        screen = np.array([size / 2, 1190]) + screen * [485, -485]
        for face in faces:
            triangle = vertices[face]
            normal = np.cross(triangle[1] - triangle[0], triangle[2] - triangle[0])
            length = np.linalg.norm(normal)
            if length < 1e-8:
                continue
            normal /= length
            if normal @ camera < -.05:
                continue
            brightness = .70 + .30 * max(0, normal @ light)
            fill = tuple(int(c) for c in np.minimum(255, rgb * brightness + 8)) + (255,)
            polygons.append((triangle.mean(axis=0) @ camera, screen[face], fill))
    draw = ImageDraw.Draw(canvas)
    for _, points, fill in sorted(polygons, key=lambda item: item[0]):
        draw.polygon([tuple(p) for p in points], fill=fill)
    canvas.resize((700, 700), Image.Resampling.LANCZOS).save(ROOT / "luna.webp")


if __name__ == "__main__":
    ROOT.mkdir(parents=True, exist_ok=True)
    make_figure()
    export_glb()
    export_poster()
