package com.bdv_waifu.waifu_cloud.storage;

import com.bdv_waifu.waifu_cloud.config.MinioProperties;
import com.bdv_waifu.waifu_cloud.domain.StorageException;
import com.bdv_waifu.waifu_cloud.domain.StoredObjectDomain;
import io.minio.*;
import io.minio.errors.ErrorResponseException;
import org.springframework.stereotype.Component;
import java.io.InputStream;

@Component
public class MinioObjectStorage implements ObjectStorage {
	private final MinioClient client;
	private final String bucket;
	public MinioObjectStorage(MinioClient client, MinioProperties properties) { this.client = client; this.bucket = properties.bucket(); }

	@Override public void put(String key, InputStream content, long size, String contentType) {
		try { client.putObject(PutObjectArgs.builder().bucket(bucket).object(key).stream(content, size, -1L).contentType(contentType).build()); }
		catch (Exception failure) { throw new StorageException("Could not write object", failure); }
	}
	@Override public StoredObjectDomain open(String key) {
		try {
			var stat = client.statObject(StatObjectArgs.builder().bucket(bucket).object(key).build());
			var stream = client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build());
			return new StoredObjectDomain(key, stat.size(), stat.contentType(), stream);
		} catch (Exception failure) { throw new StorageException("Could not read object", failure); }
	}
	@Override public boolean exists(String key) {
		try { client.statObject(StatObjectArgs.builder().bucket(bucket).object(key).build()); return true; }
		catch (ErrorResponseException failure) {
			if ("NoSuchKey".equals(failure.errorResponse().code()) || "NoSuchObject".equals(failure.errorResponse().code())) return false;
			throw new StorageException("Could not inspect object", failure);
		} catch (Exception failure) { throw new StorageException("Could not inspect object", failure); }
	}
	@Override public void delete(String key) {
		try { client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(key).build()); }
		catch (Exception failure) { throw new StorageException("Could not remove object", failure); }
	}
}
