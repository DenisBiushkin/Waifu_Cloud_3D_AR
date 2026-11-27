package com.bdv_waifu.waifu_cloud.domain;

/** Lifecycle of a single generation job. Stored as the enum name in VARCHAR(16). */
public enum JobStatus {
	QUEUED, RUNNING, DONE, FAILED
}
