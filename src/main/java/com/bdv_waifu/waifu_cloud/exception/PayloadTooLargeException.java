package com.bdv_waifu.waifu_cloud.exception;

/** Upload exceeds the configured limit: HTTP 413. */
public class PayloadTooLargeException extends RuntimeException {
	public PayloadTooLargeException(String message) { super(message); }
}
