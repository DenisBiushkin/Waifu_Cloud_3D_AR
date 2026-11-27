package com.bdv_waifu.waifu_cloud.controller.api;

import com.bdv_waifu.waifu_cloud.dto.JobStatusDto;
import com.bdv_waifu.waifu_cloud.mapper.JwtUserMapper;
import com.bdv_waifu.waifu_cloud.service.JobService;
import com.bdv_waifu.waifu_cloud.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/jobs")
@SecurityRequirement(name = "keycloak")
public class JobsController {
	private final JobService jobs;
	private final UserService users;
	private final JwtUserMapper identities;

	@Operation(summary = "Статус задания", description = "Доступно только владельцу фигурки")
	@ApiResponse(responseCode = "200", description = "Текущее состояние задания")
	@ApiResponse(responseCode = "404", description = "Задание не найдено или принадлежит другому владельцу")
	@GetMapping("/{jobId}")
	public JobStatusDto status(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID jobId) {
		return jobs.status(users.resolve(identities.toDomain(jwt)).id(), jobId);
	}
}
