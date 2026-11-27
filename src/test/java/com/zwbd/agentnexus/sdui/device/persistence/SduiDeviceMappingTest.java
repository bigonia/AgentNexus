package com.zwbd.agentnexus.sdui.device.persistence;

import jakarta.persistence.Column;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SduiDeviceMappingTest {

    @Test
    void mapsAccumulatedUptimeToTheCanonicalSchemaColumn() throws NoSuchFieldException {
        Column column = SduiDevice.class.getDeclaredField("totalUptimeS").getAnnotation(Column.class);

        assertThat(column).isNotNull();
        assertThat(column.name()).isEqualTo("total_uptimes");
    }
}
