package io.github.libreluoka.naruru;

import static org.junit.Assert.assertArrayEquals;

import java.util.ArrayList;
import org.junit.Test;

public class AuthorizedAppSnapshotFieldsTest {
    @Test public void labelCannotChangeUidOrStateFields() {
        ArrayList<String> fields = new ArrayList<>();
        AuthorizedAppSnapshotFields.append(
                fields, "com.example.client", "Label\t99999\t0\ncontinued", 12345, 1,
                10, 0, "sha256:abc");

        assertArrayEquals(new String[] {
                "com.example.client",
                "Label\t99999\t0\ncontinued",
                "12345",
                "1",
                "10",
                "0",
                "sha256:abc",
        }, fields.toArray(new String[0]));
    }
}
