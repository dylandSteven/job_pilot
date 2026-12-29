package com.dyland.jobpilot.apply;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AiFormFillerTest {

    @Test
    void phoneFieldsGetTheFrenchNationalNumber() {
        assertThat(AiFormFiller.frenchPhone("+33 7 59 36 26 68")).isEqualTo("0759362668");
        assertThat(AiFormFiller.frenchPhone("+33759362668")).isEqualTo("0759362668");
        AiFormFiller.Field phone = new AiFormFiller.Field();
        phone.type = "text";
        phone.label = "Téléphone (Portable) (Obligatoire)";
        assertThat(AiFormFiller.phoneSafe(phone, "+33759362668")).isEqualTo("0759362668");
        AiFormFiller.Field name = new AiFormFiller.Field();
        name.type = "text";
        name.label = "Nom";
        assertThat(AiFormFiller.phoneSafe(name, "Saldana")).isEqualTo("Saldana");
    }
}
