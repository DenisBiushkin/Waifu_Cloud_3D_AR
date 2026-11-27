package com.bdv_waifu.waifu_cloud.exception;

/** Resource was not found or does not belong to the caller: HTTP 404. */
public class NotFoundException extends RuntimeException {
	public NotFoundException(String message) { super(message); }
}
