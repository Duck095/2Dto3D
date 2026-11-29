package com.exe.morphia3d.service.impl;


import com.exe.morphia3d.dto.request.LoginRequest;
import com.exe.morphia3d.dto.request.RegisterRequest;
import com.exe.morphia3d.dto.response.AuthResponse;
import com.exe.morphia3d.entity.User;
import com.exe.morphia3d.mapper.UserMapper;
import com.exe.morphia3d.repository.UserRepository;
import com.exe.morphia3d.security.JwtUtil;
import com.exe.morphia3d.security.UserPrincipal;
import com.exe.morphia3d.service.AuthService;
import com.exe.morphia3d.service.DuplicateRegistrationException;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtUtil jwtUtil;
    private final UserMapper userMapper;
    private final EntityManager entityManager;

    @Override
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        if (userRepository.existsByEmail(request.getEmail())) {
            throw new DuplicateRegistrationException();
        }

        User user = userMapper.toEntity(request);
        user.setPassword(passwordEncoder.encode(request.getPassword()));
        // PostgreSQL defaults enforce the least-privilege registration contract.
        user.setRole(null);
        user.setStatus(null);
        userRepository.save(user);
        entityManager.flush();
        entityManager.refresh(user);
        return userMapper.toAuthResponse(user);
    }

    @Override
    public AuthResponse login(LoginRequest request) {
        Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(request.getEmail(), request.getPassword())
        );

        UserPrincipal userPrincipal = (UserPrincipal) authentication.getPrincipal();
        User user = userRepository.findByEmail(request.getEmail()).orElseThrow();

        String token = jwtUtil.generateToken(userPrincipal);

        AuthResponse response = userMapper.toAuthResponse(user);
        response.setToken(token);
        return response;
    }
}
