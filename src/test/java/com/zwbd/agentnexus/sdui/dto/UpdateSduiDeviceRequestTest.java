package com.zwbd.agentnexus.sdui.dto;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class UpdateSduiDeviceRequestTest {

    private static Validator validator;
    private static AutoCloseable validatorFactory;

    @BeforeAll
    static void createValidator() {
        var factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
        validatorFactory = factory::close;
    }

    @AfterAll
    static void closeValidator() throws Exception {
        validatorFactory.close();
    }

    @Test
    void rejectsBlankNameInsteadOfSilentlyReportingNoopAsSuccess() {
        var violations = validator.validate(new UpdateSduiDeviceRequest("   ", null));

        assertThat(violations).extracting("message").contains("name must not be blank");
    }

    @Test
    void rejectsNameLongerThanDeviceColumnLimit() {
        var violations = validator.validate(new UpdateSduiDeviceRequest("x".repeat(256), null));

        assertThat(violations).extracting("message").contains("name must be at most 255 characters");
    }

    @Test
    void allowsOmittedNameWhenUpdatingOrClearingNotes() {
        assertThat(validator.validate(new UpdateSduiDeviceRequest(null, ""))).isEmpty();
    }
}
