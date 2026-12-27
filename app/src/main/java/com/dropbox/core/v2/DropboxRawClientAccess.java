package com.dropbox.core.v2;

/**
 * Gives app code access to the raw client backing a {@link DbxClientV2} so we can issue
 * endpoints with a compat request payload when the generated SDK request is broken.
 */
public final class DropboxRawClientAccess {
    private DropboxRawClientAccess() {
    }

    public static DbxRawClientV2 rawClient(DbxClientV2 client) {
        return client._client;
    }
}
