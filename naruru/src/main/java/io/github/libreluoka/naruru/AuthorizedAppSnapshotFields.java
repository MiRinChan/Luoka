package io.github.libreluoka.naruru;

import java.util.List;

final class AuthorizedAppSnapshotFields {
    static final int FIELD_COUNT = 7;

    private AuthorizedAppSnapshotFields() {}

    static void append(List<String> fields, String packageName, String label, int uid, int state,
            int userId, int mode, String signingDigest) {
        fields.add(packageName);
        fields.add(label);
        fields.add(Integer.toString(uid));
        fields.add(Integer.toString(state));
        fields.add(Integer.toString(userId));
        fields.add(Integer.toString(mode));
        fields.add(signingDigest);
    }

}
