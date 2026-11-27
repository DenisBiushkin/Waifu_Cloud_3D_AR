package com.bdv_waifu.waifu_cloud.storage;

import com.bdv_waifu.waifu_cloud.domain.StoredObjectDomain;
import java.io.InputStream;

/** Application port: services depend on this interface, never on the MinIO SDK. */
public interface ObjectStorage {
	void put(String key, InputStream content, long size, String contentType);
	StoredObjectDomain open(String key);
	boolean exists(String key);
	void delete(String key);
}
