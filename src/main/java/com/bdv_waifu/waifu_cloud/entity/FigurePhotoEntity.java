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
@Table(name = "figure_photos")
public class FigurePhotoEntity {

	@Id
	private UUID id;

	@Column(name = "figure_id", nullable = false)
	private UUID figureId;

	@Column(name = "s3_key", nullable = false)
	private String s3Key;

	@Column(name = "ordinal", nullable = false)
	private int ordinal;

	@Column(name = "is_selected", nullable = false)
	private boolean selected;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@PrePersist
	void onCreate() { if (createdAt == null) createdAt = Instant.now(); }
}
