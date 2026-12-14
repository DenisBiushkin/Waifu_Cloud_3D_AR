package com.bdv_waifu.waifu_cloud.mapper;

import com.bdv_waifu.waifu_cloud.domain.FigurePhotoDomain;
import com.bdv_waifu.waifu_cloud.entity.FigurePhotoEntity;
import org.mapstruct.Mapper;

@Mapper(config = MappingConfig.class)
public interface FigurePhotoMapper {
	FigurePhotoDomain toDomain(FigurePhotoEntity entity);
	FigurePhotoEntity toEntity(FigurePhotoDomain domain);
}
