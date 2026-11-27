package com.bdv_waifu.waifu_cloud.controller.internal;

import com.bdv_waifu.waifu_cloud.dto.*;
import com.bdv_waifu.waifu_cloud.service.JobService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.UUID;

/** Worker-only queue API, protected by the worker role (JWT of the waifu-worker client). */
@RequiredArgsConstructor
@RestController
@RequestMapping("/internal/jobs")
@SecurityRequirement(name = "keycloak")
public class WorkerJobController {
	private final JobService jobs;

	@Operation(summary = "Захватить следующее задание", description = "Атомарно переводит старейшее QUEUED-задание в RUNNING с арендой")
	@ApiResponse(responseCode = "200", description = "Задание захвачено, выдан lease token")
	@ApiResponse(responseCode = "404", description = "В очереди нет доступных заданий")
	@PostMapping("/claim")
	public ClaimJobDto claim() {
		return jobs.claim();
	}

	@Operation(summary = "Продлить аренду", description = "Сдвигает lease_expires_at на leaseSeconds вперёд")
	@ApiResponse(responseCode = "200", description = "Аренда продлена")
	@ApiResponse(responseCode = "404", description = "Задание не найдено")
	@ApiResponse(responseCode = "409", description = "Недействительный или просроченный lease token")
	@PostMapping("/{jobId}/heartbeat")
	public HeartbeatResponse heartbeat(@PathVariable UUID jobId, @RequestBody HeartbeatRequest request) {
		return jobs.heartbeat(jobId, request);
	}

	@Operation(summary = "Исходные фото задания", description = "Байты фото с порядковым номером ordinal (1-based); без ordinal отдаётся первое фото; аренда проверяется по заголовку X-Lease-Token")
	@ApiResponse(responseCode = "200", description = "Байты фото JPEG/PNG")
	@ApiResponse(responseCode = "404", description = "Задание или фото с таким ordinal не найдены")
	@ApiResponse(responseCode = "409", description = "Недействительный или просроченный lease token")
	@GetMapping(value = {"/{jobId}/source", "/{jobId}/source/{ordinal}"})
	public ResponseEntity<Resource> source(@PathVariable UUID jobId,
		@PathVariable(required = false) Integer ordinal,
		@RequestHeader("X-Lease-Token") UUID leaseToken) {
		var object = jobs.source(jobId, leaseToken, ordinal == null ? 1 : ordinal);
		return ResponseEntity.ok()
			.contentType(MediaType.parseMediaType(object.contentType()))
			.contentLength(object.size())
			.body(new InputStreamResource(object.content()));
	}

	@Operation(summary = "Завершить задание моделью", description = "Сохраняет GLB, помечает фото selectedOrdinal выбранным (1-based, по умолчанию 1) и переводит задание в DONE; аренда и статус проверяются строго")
	@ApiResponse(responseCode = "200", description = "Модель сохранена, статус DONE и номер выбранного кадра")
	@ApiResponse(responseCode = "400", description = "Фото с таким selectedOrdinal не существует; задание остаётся RUNNING")
	@ApiResponse(responseCode = "404", description = "Задание не найдено")
	@ApiResponse(responseCode = "409", description = "Недействительный/просроченный lease token или статус не RUNNING")
	@PostMapping(value = "/{jobId}/complete", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public CompleteJobResultDto complete(@PathVariable UUID jobId, @RequestParam("leaseToken") UUID leaseToken,
		@RequestParam("mock") boolean mock,
		@RequestParam(value = "selectedOrdinal", defaultValue = "1") int selectedOrdinal,
		@RequestParam("model") MultipartFile model) {
		return jobs.complete(jobId, leaseToken, mock, selectedOrdinal, model);
	}

	@Operation(summary = "Сообщить о неудаче", description = "Переводит задание в FAILED с текстом ошибки")
	@ApiResponse(responseCode = "200", description = "Статус FAILED")
	@ApiResponse(responseCode = "404", description = "Задание не найдено")
	@ApiResponse(responseCode = "409", description = "Недействительный/просроченный lease token или статус не RUNNING")
	@PostMapping("/{jobId}/fail")
	public CompleteJobResultDto fail(@PathVariable UUID jobId, @RequestBody FailJobRequest request) {
		return jobs.fail(jobId, request);
	}
}
