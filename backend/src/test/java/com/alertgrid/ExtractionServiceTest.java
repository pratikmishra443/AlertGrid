package com.alertgrid;

import com.alertgrid.model.Notice;
import com.alertgrid.service.ExtractionService;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtractionServiceTest {
    @Test
    void heuristicParserExtractsTitleDeadlineVenueAndGroups() {
        Notice notice = ExtractionService.heuristicParse(
                "Project submission deadline 2027-01-20 15:30\nVenue: Lab 4\nCSE students");

        assertEquals("Project submission deadline 2027-01-20 15:30", notice.getTitle());
        assertTrue(notice.getDeadline().startsWith("2027-01-20T15:30"));
        assertEquals("Lab 4", notice.getVenue());
        assertEquals("CSE", notice.getTargetGroups().get(0));
    }

    @Test
    void modelParserCoercesGroupsAndDefaultsMalformedDeadline() {
        Notice notice = ExtractionService.parseModelJson(
                "{\"title\":\"Review me\",\"deadline\":\"not-a-date\",\"targetGroups\":[1,{\"name\":\"CSE\"},\"ECE\"],\"confidence\":4}");

        assertEquals("Review me", notice.getTitle());
        assertTrue(notice.getDeadline().endsWith("+05:30"));
        assertEquals(List.of("CSE", "ECE"), notice.getTargetGroups());
        assertEquals(1.0, notice.getConfidence());
    }

    @Test
    void decodesSupportedMimeWithWhitespace() {
        byte[] png = new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
        String encoded = "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
        String withWhitespace = encoded.replace(",", ",\n");

        ExtractionService.DecodedImage decoded = ExtractionService.decodeImage(withWhitespace);

        assertEquals("image/png", decoded.contentType());
        assertEquals("png", decoded.extension());
        assertEquals(8, decoded.bytes().length);
    }

    @Test
    void rejectsMalformedBase64() {
        assertThrows(IllegalArgumentException.class,
                () -> ExtractionService.decodeImage("data:image/png;base64,abc$%"));
    }

    @Test
    void rejectsImagesOverFiveMegabytes() {
        byte[] oversized = new byte[ExtractionService.MAX_IMAGE_BYTES + 1];
        oversized[0] = (byte) 0x89;
        oversized[1] = 'P';
        oversized[2] = 'N';
        oversized[3] = 'G';
        String encoded = "data:image/png;base64," + Base64.getEncoder().encodeToString(oversized);

        assertThrows(IllegalArgumentException.class, () -> ExtractionService.decodeImage(encoded));
    }
}
