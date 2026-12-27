package com.example.controller;

import com.example.dto.vacancy.VacancyModerationComment;
import com.example.enums.AppLanguage;
import com.example.enums.VacancyModeration;
import com.example.service.VacancyService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class VacancyModerationAccessTest {
    @Configuration
    @EnableMethodSecurity(proxyTargetClass = true)
    static class Config {
        @Bean VacancyService service() { return mock(VacancyService.class); }
        @Bean VacancyController controller(VacancyService service) { return new VacancyController(service); }
    }

    @Test void adminAndSuperAdminCanViewAndModerateVacancies() {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            var controller = context.getBean(VacancyController.class);
            var service = context.getBean(VacancyService.class);
            var comment = new VacancyModerationComment();
            for (String role : List.of("ADMIN", "SUPER_ADMIN")) {
                authenticate(role);
                controller.moderationQueue(1, 12, AppLanguage.UZ);
                controller.vacancyModeration(10L, comment, VacancyModeration.PUBLISHED, AppLanguage.UZ);
                controller.vacancyModeration(10L, comment, VacancyModeration.REJECTED, AppLanguage.UZ);
            }
            verify(service, times(2)).getModerationQueue(1, 12, AppLanguage.UZ);
            verify(service, times(2)).vacancyModeration(10L, VacancyModeration.PUBLISHED, comment, AppLanguage.UZ);
            verify(service, times(2)).vacancyModeration(10L, VacancyModeration.REJECTED, comment, AppLanguage.UZ);
        } finally { SecurityContextHolder.clearContext(); }
    }

    @Test void buyerAndSellerCannotAccessModeration() {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            var controller = context.getBean(VacancyController.class);
            for (String role : List.of("BUYER", "SELLER")) {
                authenticate(role);
                assertThrows(AccessDeniedException.class, () -> controller.moderationQueue(1, 12, AppLanguage.UZ));
                assertThrows(AccessDeniedException.class, () -> controller.vacancyModeration(
                        10L, new VacancyModerationComment(), VacancyModeration.PUBLISHED, AppLanguage.UZ));
            }
            verifyNoInteractions(context.getBean(VacancyService.class));
        } finally { SecurityContextHolder.clearContext(); }
    }

    private void authenticate(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                role, "", List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }
}
