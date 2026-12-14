package com.bdv_waifu.waifu_cloud.exception;

/** State conflicts with the request (invalid lease, model not ready, ...): HTTP 409. */
public class ConflictException extends RuntimeException {
	public ConflictException(String message) { super(message); }
}
