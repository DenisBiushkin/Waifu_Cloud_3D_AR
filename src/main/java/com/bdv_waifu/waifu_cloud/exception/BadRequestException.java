package com.bdv_waifu.waifu_cloud.exception;

/** Malformed or unreadable request content: HTTP 400. */
public class BadRequestException extends RuntimeException {
	public BadRequestException(String message) { super(message); }
}
