package com.bdv_waifu.waifu_cloud.domain;

import java.io.IOException;
import java.io.InputStream;

public record StoredObjectDomain(String key, long size, String contentType, InputStream content) implements AutoCloseable {
	@Override public void close() throws IOException { content.close(); }
}
