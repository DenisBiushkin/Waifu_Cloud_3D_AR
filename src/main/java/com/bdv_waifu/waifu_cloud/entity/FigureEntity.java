package com.bdv_waifu.waifu_cloud.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;
import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "figures")
public class FigureEntity {

	@Id
	private UUID id;

	@Column(name = "user_id", nullable = false)
	private UUID userId;

	@Column(name = "original_key", nullable = false)
	private String originalKey;

	@Column(name = "model_key")
	private String modelKey;

	@Column(name = "model_content_type")
	private String modelContentType;

	@Column(name = "mock", nullable = false)
	private boolean mock;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@PrePersist
	void onCreate() {
		Instant now = Instant.now();
		if (createdAt == null) createdAt = now;
		if (updatedAt == null) updatedAt = now;
	}

	@PreUpdate
	void onUpdate() { updatedAt = Instant.now(); }
}
