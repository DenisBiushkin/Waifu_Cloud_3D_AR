package com.bdv_waifu.waifu_cloud.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Enables the periodic requeue of expired job leases. */
@Configuration
@EnableScheduling
public class SchedulingConfig { }
