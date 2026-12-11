package com.bdv_waifu.waifu_cloud;

import com.bdv_waifu.waifu_cloud.domain.StoredObjectDomain;
import com.bdv_waifu.waifu_cloud.exception.BadRequestException;
import com.bdv_waifu.waifu_cloud.service.ArModelService;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class ArModelServiceTests {
	private final ArModelService service = new ArModelService();
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final byte[] BINARY = {0, 17, 34, 51, 68, 85, 102, 119};

	@Test
	void scalesToCentimetresAndPlacesBottomAtZeroWithoutChangingBinary() throws Exception {
		byte[] source = glb("{\"mesh\":0}");
		try (var result = service.prepare(object(source), "20")) {
			byte[] output = result.content().readAllBytes();
			assertEquals(output.length, result.size());
			assertEquals(output.length, buffer(output).getInt(8));
			JsonNode tree = json(output);
			var placement = tree.path("nodes").get(1);
			assertEquals(0.05, placement.path("scale").get(1).asDouble(), 1e-10);
			assertEquals(0.05, placement.path("translation").get(1).asDouble(), 1e-10);
			assertEquals(0.05, placement.path("translation").get(2).asDouble(), 1e-10);
			assertEquals(0, placement.path("children").get(0).asInt());
			assertEquals(1, tree.path("scenes").get(0).path("nodes").get(0).asInt());
			assertArrayEquals(java.util.Arrays.copyOfRange(source, 20 + buffer(source).getInt(12), source.length),
				java.util.Arrays.copyOfRange(output, 20 + buffer(output).getInt(12), output.length));
		}
	}

	@Test
	void respectsExistingNodeTransformsBeforeChoosingTheContactPoint() throws Exception {
		try (var result = service.prepare(object(glb("{\"mesh\":0,\"translation\":[10,5,-2]}")), "20")) {
			var placement = json(result.content().readAllBytes()).path("nodes").get(1);
			assertEquals(-0.5, placement.path("translation").get(0).asDouble(), 1e-10);
			assertEquals(-0.2, placement.path("translation").get(1).asDouble(), 1e-10);
			assertEquals(0.15, placement.path("translation").get(2).asDouble(), 1e-10);
		}
	}

	@Test
	void respectsColumnMajorMatrixTransforms() throws Exception {
		String node = "{\"mesh\":0,\"matrix\":[1,0,0,0,0,2,0,0,0,0,1,0,10,5,-2,1]}";
		try (var result = service.prepare(object(glb(node)), "40")) {
			var placement = json(result.content().readAllBytes()).path("nodes").get(1);
			assertEquals(0.05, placement.path("scale").get(1).asDouble(), 1e-10);
			assertEquals(-0.15, placement.path("translation").get(1).asDouble(), 1e-10);
		}
	}

	@Test
	void doesNotBufferTheGeometryAndClosesItsStream() throws Exception {
		byte[] bytes = glb("{\"mesh\":0}");
		var stream = new RecordingStream(bytes);
		var result = service.prepare(new StoredObjectDomain("x", bytes.length, "model/gltf-binary", stream), "30");
		assertEquals(20 + buffer(bytes).getInt(12), stream.position());
		assertFalse(stream.closed);
		result.close();
		assertTrue(stream.closed);
	}

	@Test
	void optionalHeightKeepsOriginalBytesAndBehaviour() {
		var source = object(glb("{\"mesh\":0}"));
		assertSame(source, service.prepare(source, null));
	}

	@Test
	void rejectsInvalidHeightsAndClosesTheInput() {
		for (String value : new String[]{"0", "4", "101", "NaN", "20.5", ""}) {
			var stream = new RecordingStream(glb("{\"mesh\":0}"));
			assertThrows(BadRequestException.class,
				() -> service.prepare(new StoredObjectDomain("x", stream.available(), "model/gltf-binary", stream), value));
			assertTrue(stream.closed);
		}
		assertEquals(5, ArModelService.heightCm("5"));
		assertEquals(100, ArModelService.heightCm("100"));
	}

	@Test
	void rejectsMalformedGlbAndCyclicScenes() {
		assertThrows(BadRequestException.class, () -> service.prepare(object(new byte[24]), "20"));
		assertThrows(BadRequestException.class, () -> service.prepare(object(glb("{\"children\":[0]}")), "20"));
		assertThrows(BadRequestException.class, () -> service.prepare(object(glb("{}")), "20"));
	}

	static byte[] glb(String node) {
		String text = "{\"asset\":{\"version\":\"2.0\"},\"scene\":0,\"scenes\":[{\"nodes\":[0]}],"
			+ "\"nodes\":[" + node + "],\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0}}]}],"
			+ "\"accessors\":[{\"min\":[-2,-1,-3],\"max\":[2,3,1]}]}";
		byte[] json = text.getBytes(StandardCharsets.UTF_8);
		int padded = (json.length + 3) & ~3;
		var result = ByteBuffer.allocate(28 + padded + BINARY.length).order(ByteOrder.LITTLE_ENDIAN);
		result.putInt(0x46546c67).putInt(2).putInt(result.capacity()).putInt(padded).putInt(0x4e4f534a).put(json);
		while (result.position() < 20 + padded) result.put((byte) ' ');
		result.putInt(BINARY.length).putInt(0x004e4942).put(BINARY);
		return result.array();
	}

	private static StoredObjectDomain object(byte[] bytes) {
		return new StoredObjectDomain("x", bytes.length, "model/gltf-binary", new ByteArrayInputStream(bytes));
	}

	private static ByteBuffer buffer(byte[] bytes) { return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN); }
	private static JsonNode json(byte[] bytes) {
		return JSON.readTree(java.util.Arrays.copyOfRange(bytes, 20, 20 + buffer(bytes).getInt(12)));
	}

	private static final class RecordingStream extends ByteArrayInputStream {
		boolean closed;
		RecordingStream(byte[] bytes) { super(bytes); }
		int position() { return pos; }
		@Override public void close() throws IOException { closed = true; super.close(); }
	}
}
