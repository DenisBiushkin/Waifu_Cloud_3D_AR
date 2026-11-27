package com.bdv_waifu.waifu_cloud.mapper;

import com.bdv_waifu.waifu_cloud.domain.GenerationJobDomain;
import com.bdv_waifu.waifu_cloud.entity.GenerationJobEntity;
import org.mapstruct.Mapper;

@Mapper(config = MappingConfig.class)
public interface JobMapper {
	GenerationJobDomain toDomain(GenerationJobEntity entity);
	GenerationJobEntity toEntity(GenerationJobDomain domain);
}
