package com.dropbox.core.v2.files;

import com.dropbox.core.DbxDownloader;
import com.dropbox.core.DbxException;
import com.dropbox.core.DbxWrappedException;
import com.dropbox.core.stone.StructSerializer;
import com.dropbox.core.v2.DbxClientV2;
import com.dropbox.core.v2.DbxRawClientV2;
import com.dropbox.core.v2.DropboxRawClientAccess;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;

import java.io.IOException;
import java.util.Collections;

/**
 * Workaround for Dropbox Java SDK 7.1.x/8.0.x, whose generated
 * {@code files/get_thumbnail_v2} request includes an internal-only {@code quality} field that
 * the Dropbox API rejects with "unexpected key 'quality'". Serializes the request without it.
 *
 * <p>Can be removed once an SDK release generated from the updated API spec is available.</p>
 */
public final class DropboxThumbnailCompat {
    private DropboxThumbnailCompat() {
    }

    private static final StructSerializer<ThumbnailV2Arg> SERIALIZER = new StructSerializer<ThumbnailV2Arg>() {
        @Override
        public void serialize(ThumbnailV2Arg value, JsonGenerator g, boolean collapse) throws IOException {
            if (!collapse) {
                g.writeStartObject();
            }
            g.writeFieldName("resource");
            PathOrLink.Serializer.INSTANCE.serialize(value.getResource(), g);
            g.writeFieldName("format");
            ThumbnailFormat.Serializer.INSTANCE.serialize(value.getFormat(), g);
            g.writeFieldName("size");
            ThumbnailSize.Serializer.INSTANCE.serialize(value.getSize(), g);
            g.writeFieldName("mode");
            ThumbnailMode.Serializer.INSTANCE.serialize(value.getMode(), g);
            if (value.getExcludeMediaInfo() != null) {
                g.writeFieldName("exclude_media_info");
                g.writeBoolean(value.getExcludeMediaInfo());
            }
            if (!collapse) {
                g.writeEndObject();
            }
        }

        @Override
        public ThumbnailV2Arg deserialize(JsonParser p, boolean collapsed) {
            throw new UnsupportedOperationException("Request serialization only");
        }
    };

    public static DbxDownloader<PreviewResult> getThumbnailV2(
            DbxClientV2 client,
            PathOrLink resource,
            ThumbnailSize size
    ) throws ThumbnailV2ErrorException, DbxException {
        ThumbnailV2Arg arg = ThumbnailV2Arg.newBuilder(resource)
                .withFormat(ThumbnailFormat.JPEG)
                .withSize(size)
                .withMode(ThumbnailMode.BESTFIT)
                .build();
        DbxRawClientV2 rawClient = DropboxRawClientAccess.rawClient(client);
        try {
            return rawClient.downloadStyle(
                    rawClient.getHost().getContent(),
                    "2/files/get_thumbnail_v2",
                    arg,
                    false,
                    Collections.emptyList(),
                    SERIALIZER,
                    PreviewResult.Serializer.INSTANCE,
                    ThumbnailV2Error.Serializer.INSTANCE
            );
        } catch (DbxWrappedException ex) {
            throw new ThumbnailV2ErrorException(
                    "2/files/get_thumbnail_v2",
                    ex.getRequestId(),
                    ex.getUserMessage(),
                    (ThumbnailV2Error) ex.getErrorValue()
            );
        }
    }
}
