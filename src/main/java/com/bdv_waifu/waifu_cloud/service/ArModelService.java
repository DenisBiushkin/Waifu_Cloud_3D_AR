package com.bdv_waifu.waifu_cloud.service;

import com.bdv_waifu.waifu_cloud.domain.StoredObjectDomain;
import com.bdv_waifu.waifu_cloud.exception.BadRequestException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.SequenceInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Adjusts static GLB placement in its JSON header; streams geometry/textures unchanged. */
@Service
public class ArModelService {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final int GLB = 0x46546c67;
	private static final int JSON_CHUNK = 0x4e4f534a;
	private static final int MAX_JSON_BYTES = 4 * 1024 * 1024;

	public static int heightCm(String value) {
		try {
			int height = Integer.parseInt(value);
			if (height >= 5 && height <= 100) return height;
		} catch (NumberFormatException ignored) { }
		throw new BadRequestException("Высота фигурки должна быть целым числом от 5 до 100 см");
	}

	public StoredObjectDomain prepare(StoredObjectDomain source, String heightCm) {
		if (heightCm == null) return source;
		try {
			int height = heightCm(heightCm);
			byte[] header = source.content().readNBytes(20);
			if (header.length != 20) throw invalidModel();
			var input = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
			if (input.getInt() != GLB || input.getInt() != 2 || Integer.toUnsignedLong(input.getInt()) != source.size())
				throw invalidModel();
			int oldJsonLength = input.getInt();
			if (oldJsonLength <= 0 || oldJsonLength > MAX_JSON_BYTES || oldJsonLength % 4 != 0
				|| oldJsonLength > source.size() - 20 || input.getInt() != JSON_CHUNK) throw invalidModel();
			byte[] oldJson = source.content().readNBytes(oldJsonLength);
			if (oldJson.length != oldJsonLength) throw invalidModel();
			var tree = (ObjectNode) JSON.readTree(oldJson);
			if (!tree.path("animations").isEmpty() || !tree.path("skins").isEmpty()) throw invalidModel();
			int sceneIndex = tree.path("scene").asInt(0);
			var scene = (ObjectNode) tree.path("scenes").get(sceneIndex);
			var nodes = (ArrayNode) tree.path("nodes");
			var roots = (ArrayNode) scene.path("nodes");
			var bounds = new Bounds();
			for (var root : roots) collectBounds(tree, root.asInt(), identity(), new HashSet<>(), bounds);
			double originalHeight = bounds.max[1] - bounds.min[1];
			if (!Double.isFinite(originalHeight) || originalHeight < 1e-8) throw invalidModel();
			double scale = height / 100.0 / originalHeight;
			// Some loaders reserve "world" for their synthetic root and otherwise
			// lose the transform of a new parent above a trimesh-exported world node.
			for (int i = 0; i < nodes.size(); i++) {
				if ("world".equals(nodes.get(i).path("name").asString()))
					((ObjectNode) nodes.get(i)).put("name", "Waifu source world " + i);
			}
			var placement = nodes.addObject();
			placement.put("name", "Waifu AR placement");
			placement.set("children", roots.deepCopy());
			placement.putArray("scale").add(scale).add(scale).add(scale);
			placement.putArray("translation")
				.add(-(bounds.min[0] + bounds.max[0]) * scale / 2)
				.add(-bounds.min[1] * scale)
				.add(-(bounds.min[2] + bounds.max[2]) * scale / 2);
			scene.putArray("nodes").add(nodes.size() - 1);
			byte[] json = JSON.writeValueAsBytes(tree);
			int newJsonLength = (json.length + 3) & ~3;
			long newLength = source.size() + newJsonLength - oldJsonLength;
			if (newLength > Integer.MAX_VALUE) throw invalidModel();
			var prefix = ByteBuffer.allocate(20 + newJsonLength).order(ByteOrder.LITTLE_ENDIAN);
			prefix.putInt(GLB).putInt(2).putInt((int) newLength).putInt(newJsonLength).putInt(JSON_CHUNK).put(json);
			while (prefix.hasRemaining()) prefix.put((byte) ' ');
			return new StoredObjectDomain(source.key(), newLength, "model/gltf-binary",
				new SequenceInputStream(new ByteArrayInputStream(prefix.array()), source.content()));
		} catch (IOException | RuntimeException failure) {
			try { source.close(); } catch (IOException closeFailure) { failure.addSuppressed(closeFailure); }
			if (failure instanceof BadRequestException badRequest) throw badRequest;
			throw invalidModel();
		}
	}

	private static void collectBounds(JsonNode tree, int index, double[] parent, Set<Integer> path, Bounds bounds) {
		if (path.size() > 64 || !path.add(index)) throw invalidModel();
		var node = tree.path("nodes").get(index);
		if (node == null) throw invalidModel();
		double[] transform = multiply(parent, localTransform(node));
		if (node.has("mesh")) {
			var mesh = tree.path("meshes").get(node.path("mesh").asInt());
			for (var primitive : mesh.path("primitives")) {
				if (!primitive.path("targets").isEmpty()) throw invalidModel();
				var position = primitive.path("attributes").get("POSITION");
				if (position == null) throw invalidModel();
				var accessor = tree.path("accessors").get(position.asInt());
				double[] min = vector(accessor.path("min"), 3);
				double[] max = vector(accessor.path("max"), 3);
				for (int corner = 0; corner < 8; corner++) {
					double[] point = new double[3];
					for (int axis = 0; axis < 3; axis++) point[axis] = (corner & (1 << axis)) == 0 ? min[axis] : max[axis];
					bounds.include(transform, point);
				}
			}
		}
		for (var child : node.path("children")) collectBounds(tree, child.asInt(), transform, path, bounds);
		path.remove(index);
	}

	private static double[] localTransform(JsonNode node) {
		if (node.has("matrix")) return vector(node.get("matrix"), 16);
		double[] m = identity();
		if (node.has("rotation")) {
			double[] q = vector(node.get("rotation"), 4);
			double x = q[0], y = q[1], z = q[2], w = q[3];
			m[0] = 1 - 2 * (y*y + z*z); m[1] = 2 * (x*y + z*w); m[2] = 2 * (x*z - y*w);
			m[4] = 2 * (x*y - z*w); m[5] = 1 - 2 * (x*x + z*z); m[6] = 2 * (y*z + x*w);
			m[8] = 2 * (x*z + y*w); m[9] = 2 * (y*z - x*w); m[10] = 1 - 2 * (x*x + y*y);
		}
		if (node.has("scale")) {
			double[] scale = vector(node.get("scale"), 3);
			for (int column = 0; column < 3; column++) for (int row = 0; row < 3; row++) m[column*4 + row] *= scale[column];
		}
		if (node.has("translation")) {
			double[] translation = vector(node.get("translation"), 3);
			System.arraycopy(translation, 0, m, 12, 3);
		}
		return m;
	}

	private static double[] vector(JsonNode node, int size) {
		if (node == null || !node.isArray() || node.size() != size) throw invalidModel();
		double[] result = new double[size];
		for (int i = 0; i < size; i++) {
			if (!node.get(i).isNumber()) throw invalidModel();
			result[i] = node.get(i).asDouble();
			if (!Double.isFinite(result[i])) throw invalidModel();
		}
		return result;
	}

	private static double[] identity() {
		double[] result = new double[16];
		result[0] = result[5] = result[10] = result[15] = 1;
		return result;
	}

	private static double[] multiply(double[] a, double[] b) {
		double[] result = new double[16];
		for (int column = 0; column < 4; column++) for (int row = 0; row < 4; row++)
			for (int k = 0; k < 4; k++) result[column*4 + row] += a[k*4 + row] * b[column*4 + k];
		return result;
	}

	private static BadRequestException invalidModel() {
		return new BadRequestException("Не удалось подготовить размер модели для AR. Открой исходную 3D-модель или создай её заново");
	}

	private static final class Bounds {
		final double[] min = new double[3];
		final double[] max = new double[3];
		Bounds() { Arrays.fill(min, Double.POSITIVE_INFINITY); Arrays.fill(max, Double.NEGATIVE_INFINITY); }
		void include(double[] transform, double[] point) {
			for (int axis = 0; axis < 3; axis++) {
				double coordinate = transform[12 + axis];
				for (int k = 0; k < 3; k++) coordinate += transform[k*4 + axis] * point[k];
				min[axis] = Math.min(min[axis], coordinate);
				max[axis] = Math.max(max[axis], coordinate);
			}
		}
	}
}
