package uk.appsthatmatter.storage.connector.sharepoint;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class QuickXorHashTest {
    /** Vectors from rclone's quickxorhash tests, which were checked against OneDrive. Inputs are base64. */
    @ParameterizedTest
    @CsvSource({
            "'', AAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "Sg==, SgAAAAAAAAAAAAAAAQAAAAAAAAA=",
            "0pZP, 0rDEEwAAAAAAAAAAAwAAAAAAAAA=",
            "/aNzzCFPS/A=, /RjFHJgRgicsAR4ACAAAAAAAAAA=",
            "2fuxhBJXtpWFe8dOfdGeHw==, O9tHLAghgSvYohKFyMMxnNCHaHg=",
            "T6LYJIfDh81JrAK309H2JMJTXis=, zBTHrspn3mEcohlJdIUAbjGNaNg=",
            "qQ70RB++JAR5ljNv3lJt1PpqETPsckopfonItu18Cr3E, FkJaeg/0Z5+euShYlLpE2tJh+Lo=",
            "sa6SHK9z/G505bysK5KgRO2z2cTksDkLoFc7sv0tWBmf2G2mCiozf2Ce6EIO+W1fRsrrtn/eeOAV, xZg1CwMNAjN0AIXw2yh4+1N3oos=",
    })
    void matchesKnownDigests(String input, String expected) {
        byte[] bytes = Base64.getDecoder().decode(input);
        assertThat(QuickXorHash.of(bytes)).isEqualTo(expected);
        for (int block : new int[]{1, 2, 7, 16, 64}) {
            var hash = new QuickXorHash();
            for (int i = 0; i < bytes.length; i += block) hash.update(bytes, i, Math.min(block, bytes.length - i));
            assertThat(hash.base64()).as("in blocks of %d", block).isEqualTo(expected);
        }
    }

    @ParameterizedTest
    @CsvSource({"1", "159", "160", "161", "1000"})
    void givesTheSameDigestWhateverTheBlockSize(int length) {
        byte[] bytes = new byte[length * 37];
        new java.util.Random(length).nextBytes(bytes);
        var whole = QuickXorHash.of(bytes);
        var hash = new QuickXorHash();
        for (int i = 0; i < bytes.length; i += length) hash.update(bytes, i, Math.min(length, bytes.length - i));
        assertThat(hash.base64()).isEqualTo(whole);
    }
}
