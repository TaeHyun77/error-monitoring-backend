package com.errormonitor.server.project;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class MonitoredProject {
    private String id;
    private String githubRepo; // AI 분석이 clone할 저장소
    private String appPackage;
}
