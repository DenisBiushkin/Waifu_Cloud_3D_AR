package com.bdv_waifu.waifu_cloud.exception;

import com.bdv_waifu.waifu_cloud.domain.StorageException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MultipartException;

import java.time.Instant;
import java.util.Map;

/** Single place mapping domain errors to the HTTP codes used by the API contracts. */
@RestControllerAdvice
public class ApiExceptionHandler {
	private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

	@ExceptionHandler(NotFoundException.class)
	ResponseEntity<Map<String, Object>> notFound(NotFoundException failure) {
		return error(HttpStatus.NOT_FOUND, failure.getMessage());
	}

	@ExceptionHandler(ConflictException.class)
	ResponseEntity<Map<String, Object>> conflict(ConflictException failure) {
		return error(HttpStatus.CONFLICT, failure.getMessage());
	}

	@ExceptionHandler(BadRequestException.class)
	ResponseEntity<Map<String, Object>> badRequest(BadRequestException failure) {
		return error(HttpStatus.BAD_REQUEST, failure.getMessage());
	}

	@ExceptionHandler({PayloadTooLargeException.class, MultipartException.class})
	ResponseEntity<Map<String, Object>> payloadTooLarge(Exception failure) {
		return error(HttpStatus.CONTENT_TOO_LARGE, "Файл превышает допустимый размер");
	}

	@ExceptionHandler(StorageException.class)
	ResponseEntity<Map<String, Object>> storage(StorageException failure) {
		log.error("Object storage failure", failure);
		return error(HttpStatus.INTERNAL_SERVER_ERROR, "Ошибка хранилища объектов");
	}

	@ExceptionHandler(Exception.class)
	ResponseEntity<Map<String, Object>> unexpected(Exception failure) {
		log.error("Unhandled failure", failure);
		return error(HttpStatus.INTERNAL_SERVER_ERROR, "Внутренняя ошибка сервера");
	}

	private ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
		return ResponseEntity.status(status).body(Map.of(
			"timestamp", Instant.now().toString(),
			"status", status.value(),
			"error", status.getReasonPhrase(),
			"message", message == null ? "" : message));
	}
}
