package com.errormonitor.server.error.group;

import com.errormonitor.server.error.group.dto.ErrorGroupResDto;
import com.errormonitor.server.error.group.repository.ErrorGroupRepository;
import com.errormonitor.server.exception.ErrorCode;
import com.errormonitor.server.exception.MonitorException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ErrorGroupServiceTest {
    private final ErrorGroupRepository repository = mock(ErrorGroupRepository.class);
    private final ErrorGroupService service = new ErrorGroupService(repository);

    @Test
    void 그룹_상태를_바꾸고_바뀐_상태를_돌려준다() {
        ErrorGroup group = group();
        when(repository.findById(1L)).thenReturn(Optional.of(group));

        ErrorGroupResDto result = service.changeStatus(1L, GroupStatus.RESOLVED);

        assertThat(group.getStatus()).isEqualTo(GroupStatus.RESOLVED);
        assertThat(result.getStatus()).isEqualTo(GroupStatus.RESOLVED);
    }

    @Test
    void 없는_그룹이면_404로_거절한다() {
        when(repository.findById(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.changeStatus(99L, GroupStatus.IGNORED))
                .isInstanceOfSatisfying(MonitorException.class, e -> {
                    assertThat(e.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.ERROR_GROUP_NOT_FOUND);
                });
    }

    @Test
    void 상태가_없으면_400으로_거절한다() {
        assertThatThrownBy(() -> service.changeStatus(1L, null))
                .isInstanceOfSatisfying(MonitorException.class,
                        e -> assertThat(e.getHttpStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(repository, never()).findById(any());
    }

    @Test
    void 쿨다운은_알린_적이_없거나_마지막_알림에서_간격이_지나야_끝난다() {
        ErrorGroup group = group();
        LocalDateTime notifiedAt = LocalDateTime.of(2026, 12, 9, 20, 0);
        Duration cooldown = Duration.ofHours(1);

        assertThat(group.isCooldownOver(notifiedAt, cooldown)).isTrue();

        group.markNotified(notifiedAt);
        assertThat(group.isCooldownOver(notifiedAt.plusMinutes(59), cooldown)).isFalse();
        assertThat(group.isCooldownOver(notifiedAt.plusHours(1), cooldown)).isTrue();
        // 늦게 도착한 더 이른 로그는 다시 알리지 않는다
        assertThat(group.isCooldownOver(notifiedAt.minusMinutes(5), cooldown)).isFalse();
    }

    private ErrorGroup group() {
        return ErrorGroup.builder()
                .projectId("ecommerce")
                .service("payment-service")
                .fingerprint("f")
                .exceptionType("java.lang.IllegalStateException")
                .build();
    }
}
