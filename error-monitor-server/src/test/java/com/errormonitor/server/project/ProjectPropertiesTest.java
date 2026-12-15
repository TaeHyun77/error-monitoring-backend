package com.errormonitor.server.project;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class ProjectPropertiesTest {

    // 프로젝트 정보의 원본이 설정 파일뿐이라, 실제 application.yml이 목록으로 바인딩되는지 확인한다
    @Test
    void application_yml의_프로젝트_목록을_읽는다() throws IOException {
        var sources = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"));
        ProjectProperties properties = new Binder(ConfigurationPropertySources.from(sources))
                .bind("monitor", ProjectProperties.class)
                .get();

        assertThat(properties.getProjects())
                .extracting(MonitoredProject::getId, MonitoredProject::getGithubRepo, MonitoredProject::getAppPackage)
                .containsExactly(tuple("ecommerce", "TaeHyun77/ecommerce-msa-backend", "com.park.ecommerce"));
        assertThat(properties.find("ecommerce")).isPresent();
        assertThat(properties.find("ticketing")).isEmpty();
    }

    @Test
    void 프로젝트가_여럿이어도_id가_올바르면_통과한다() {
        assertThatCode(() -> propertiesWith("ecommerce", "ticketing-2").validate()).doesNotThrowAnyException();
    }

    @Test
    void 프로젝트가_없으면_시작하지_않는다() {
        assertThatThrownBy(() -> propertiesWith().validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("하나 이상");
    }

    // id가 LogQL 라벨 값으로 그대로 들어가므로 따옴표 같은 문자를 막아야 한다
    @Test
    void id_형식이_틀리면_시작하지_않는다() {
        assertThatThrownBy(() -> propertiesWith("Ecommerce").validate())
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> propertiesWith("shop\", level=~\".+").validate())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void id가_중복되면_시작하지_않는다() {
        assertThatThrownBy(() -> propertiesWith("ecommerce", "ecommerce").validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("중복");
    }

    private ProjectProperties propertiesWith(String... ids) {
        ProjectProperties properties = new ProjectProperties();
        properties.setProjects(Arrays.stream(ids)
                .map(id -> new MonitoredProject(id, "owner/" + id, "com.example"))
                .toList());
        return properties;
    }
}
