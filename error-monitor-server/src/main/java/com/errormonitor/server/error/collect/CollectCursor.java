package com.errormonitor.server.error.collect;

import com.errormonitor.server.common.BaseTime;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "collect_cursors")
@Entity
public class CollectCursor extends BaseTime {
    @Id
    private String name;

    // 마지막 조회 구간의 끝 (epoch 나노초, Loki 타임스탬프와 같은 단위)
    @Column(nullable = false)
    private long positionNanos;

    public CollectCursor(String name, long positionNanos) {
        this.name = name;
        this.positionNanos = positionNanos;
    }

    public void moveTo(long positionNanos) {
        this.positionNanos = positionNanos;
    }
}
