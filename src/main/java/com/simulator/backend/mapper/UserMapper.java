package com.simulator.backend.mapper;

import com.simulator.backend.dto.UserDto;
import com.simulator.backend.entity.User;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring")
public interface UserMapper {
    UserDto toDto(User user);
}
