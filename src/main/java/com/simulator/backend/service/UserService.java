package com.simulator.backend.service;

import com.simulator.backend.dto.UserDto;
import com.simulator.backend.entity.User;
import com.simulator.backend.exception.ResourceNotFoundException;
import com.simulator.backend.mapper.UserMapper;
import com.simulator.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserRepository userRepository;
    private final UserMapper userMapper;

    @Transactional(readOnly = true)
    public UserDto getByEmail(String email) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        return userMapper.toDto(user);
    }
}
