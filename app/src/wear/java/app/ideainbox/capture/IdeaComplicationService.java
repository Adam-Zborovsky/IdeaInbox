package app.ideainbox.capture;

import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.RemoteException;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.wear.watchface.complications.data.ComplicationData;
import androidx.wear.watchface.complications.data.ComplicationType;
import androidx.wear.watchface.complications.data.LongTextComplicationData;
import androidx.wear.watchface.complications.data.MonochromaticImage;
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData;
import androidx.wear.watchface.complications.data.PlainComplicationText;
import androidx.wear.watchface.complications.data.ShortTextComplicationData;
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService;
import androidx.wear.watchface.complications.datasource.ComplicationRequest;

public class IdeaComplicationService extends ComplicationDataSourceService {

    private PendingIntent recordTapIntent() {
        Intent launch = new Intent(this, Capture.class)
                .setAction(Vault.ACTION_RECORD)
                .putExtra("instant_record", true);
        return PendingIntent.getActivity(
                this,
                21,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
    }

    private ComplicationData buildData(ComplicationType type, int queued, PendingIntent tap) {
        MonochromaticImage icon = new MonochromaticImage.Builder(
                Icon.createWithResource(this, R.drawable.ic_mic_tile)
        ).build();
        PlainComplicationText contentDesc = new PlainComplicationText.Builder("Record Idea Inbox note").build();

        if (type == ComplicationType.SHORT_TEXT) {
            String shortLabel = queued > 0 ? queued + "Q" : "Rec";
            return new ShortTextComplicationData.Builder(
                    new PlainComplicationText.Builder(shortLabel).build(),
                    contentDesc
            )
                    .setTitle(new PlainComplicationText.Builder("Idea").build())
                    .setMonochromaticImage(icon)
                    .setTapAction(tap)
                    .build();
        }
        if (type == ComplicationType.LONG_TEXT) {
            String longLabel = queued > 0 ? "Record · " + queued + " queued" : "Record Idea";
            return new LongTextComplicationData.Builder(
                    new PlainComplicationText.Builder(longLabel).build(),
                    contentDesc
            )
                    .setMonochromaticImage(icon)
                    .setTapAction(tap)
                    .build();
        }
        if (type == ComplicationType.MONOCHROMATIC_IMAGE) {
            return new MonochromaticImageComplicationData.Builder(icon, contentDesc)
                    .setTapAction(tap)
                    .build();
        }
        return null;
    }

    @Nullable
    @Override
    public ComplicationData getPreviewData(@NonNull ComplicationType type) {
        return buildData(type, 0, null);
    }

    @Override
    public void onComplicationRequest(
            @NonNull ComplicationRequest request,
            @NonNull ComplicationRequestListener listener) {
        int queued = Delivery.queue(this).length;
        ComplicationData data = buildData(request.getComplicationType(), queued, recordTapIntent());
        try {
            listener.onComplicationData(data);
        } catch (RemoteException ignored) {
        }
    }
}
