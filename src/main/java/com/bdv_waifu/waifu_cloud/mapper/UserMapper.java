package com.bdv_waifu.waifu_cloud.mapper;

import com.bdv_waifu.waifu_cloud.domain.UserDomain;
import com.bdv_waifu.waifu_cloud.dto.UserDto;
import com.bdv_waifu.waifu_cloud.entity.UserEntity;
import org.mapstruct.Mapper;

@Mapper(config = MappingConfig.class)
public interface UserMapper {
	UserDomain toDomain(UserEntity entity);
	UserEntity toEntity(UserDomain domain);
	UserDto toDto(UserDomain domain);
}
