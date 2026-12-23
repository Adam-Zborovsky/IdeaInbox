package app.ideainbox.capture;

import androidx.annotation.NonNull;
import androidx.concurrent.futures.CallbackToFutureAdapter;
import androidx.wear.protolayout.ActionBuilders;
import androidx.wear.protolayout.ColorBuilders;
import androidx.wear.protolayout.DeviceParametersBuilders;
import androidx.wear.protolayout.DimensionBuilders;
import androidx.wear.protolayout.LayoutElementBuilders;
import androidx.wear.protolayout.ModifiersBuilders;
import androidx.wear.protolayout.ResourceBuilders;
import androidx.wear.protolayout.TimelineBuilders;
import androidx.wear.tiles.RequestBuilders;
import androidx.wear.tiles.TileBuilders;
import androidx.wear.tiles.TileService;
import com.google.common.util.concurrent.ListenableFuture;

public class IdeaCompactTileService extends TileService {
    private static final String RESOURCES_VERSION = "1";
    private static final String RES_MIC = "mic_compact_glyph";

    @NonNull
    @Override
    protected ListenableFuture<TileBuilders.Tile> onTileRequest(
            @NonNull RequestBuilders.TileRequest requestParams) {
        return CallbackToFutureAdapter.getFuture(completer -> {
            int queued = Delivery.queue(this).length;
            boolean relay = Vault.prefs(this).getBoolean("relay", false);
            String subLine = queued > 0
                    ? (queued == 1 ? "1 note queued" : queued + " notes queued")
                    : (relay ? "Ready · Sync on" : "Ready · Offline");
            int subColor = queued > 0 ? 0xFFF5CC7E : 0xFF98E6CE;

            DeviceParametersBuilders.DeviceParameters dev = requestParams.getDeviceConfiguration();
            int screenW = dev != null && dev.getScreenWidthDp() > 0 ? dev.getScreenWidthDp() : 192;
            float pillWidth = Math.min(176f, Math.max(138f, screenW - 28f));

            ActionBuilders.LaunchAction launchRecord = new ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(new ActionBuilders.AndroidActivity.Builder()
                            .setPackageName(getPackageName())
                            .setClassName(Capture.class.getName())
                            .addKeyToExtraMapping("instant_record", ActionBuilders.booleanExtra(true))
                            .build())
                    .build();

            LayoutElementBuilders.LayoutElement micCircle = new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.dp(42f))
                    .setHeight(DimensionBuilders.dp(42f))
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(0xFF98E6CE))
                                    .setCorner(new ModifiersBuilders.Corner.Builder()
                                            .setRadius(DimensionBuilders.dp(21f))
                                            .build())
                                    .build())
                            .build())
                    .addContent(new LayoutElementBuilders.Image.Builder()
                            .setResourceId(RES_MIC)
                            .setWidth(DimensionBuilders.dp(20f))
                            .setHeight(DimensionBuilders.dp(20f))
                            .setColorFilter(new LayoutElementBuilders.ColorFilter.Builder()
                                    .setTint(ColorBuilders.argb(0xFF04241C))
                                    .build())
                            .build())
                    .build();

            LayoutElementBuilders.LayoutElement textStack = new LayoutElementBuilders.Column.Builder()
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
                    .addContent(new LayoutElementBuilders.Text.Builder()
                            .setText("Capture idea")
                            .setMaxLines(1)
                            .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                    .setSize(DimensionBuilders.sp(13.5f))
                                    .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                                    .setColor(ColorBuilders.argb(0xFFE7F5F0))
                                    .build())
                            .build())
                    .addContent(new LayoutElementBuilders.Spacer.Builder()
                            .setHeight(DimensionBuilders.dp(1.5f))
                            .build())
                    .addContent(new LayoutElementBuilders.Text.Builder()
                            .setText(subLine)
                            .setMaxLines(1)
                            .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                    .setSize(DimensionBuilders.sp(10.5f))
                                    .setWeight(LayoutElementBuilders.FONT_WEIGHT_NORMAL)
                                    .setColor(ColorBuilders.argb(subColor))
                                    .build())
                            .build())
                    .build();

            LayoutElementBuilders.LayoutElement pillCard = new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.dp(pillWidth))
                    .setHeight(DimensionBuilders.dp(58f))
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setClickable(new ModifiersBuilders.Clickable.Builder()
                                    .setId("compact_record")
                                    .setOnClick(launchRecord)
                                    .build())
                            .setPadding(new ModifiersBuilders.Padding.Builder()
                                    .setStart(DimensionBuilders.dp(8f))
                                    .setEnd(DimensionBuilders.dp(12f))
                                    .build())
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(0xFF082921))
                                    .setCorner(new ModifiersBuilders.Corner.Builder()
                                            .setRadius(DimensionBuilders.dp(29f))
                                            .build())
                                    .build())
                            .setBorder(new ModifiersBuilders.Border.Builder()
                                    .setWidth(DimensionBuilders.dp(1f))
                                    .setColor(ColorBuilders.argb(0xFF1D5A49))
                                    .build())
                            .setSemantics(new ModifiersBuilders.Semantics.Builder()
                                    .setContentDescription("Capture voice idea")
                                    .build())
                            .build())
                    .addContent(new LayoutElementBuilders.Row.Builder()
                            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                            .addContent(micCircle)
                            .addContent(new LayoutElementBuilders.Spacer.Builder()
                                    .setWidth(DimensionBuilders.dp(10f))
                                    .build())
                            .addContent(textStack)
                            .build())
                    .build();

            LayoutElementBuilders.Box root = new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.expand())
                    .setHeight(DimensionBuilders.expand())
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(0xFF02130F))
                                    .build())
                            .build())
                    .addContent(pillCard)
                    .build();

            TileBuilders.Tile tile = new TileBuilders.Tile.Builder()
                    .setResourcesVersion(RESOURCES_VERSION)
                    .setFreshnessIntervalMillis(60_000L)
                    .setTileTimeline(new TimelineBuilders.Timeline.Builder()
                            .addTimelineEntry(new TimelineBuilders.TimelineEntry.Builder()
                                    .setLayout(new LayoutElementBuilders.Layout.Builder()
                                            .setRoot(root)
                                            .build())
                                    .build())
                            .build())
                    .build();

            completer.set(tile);
            return "idea-compact-tile-request";
        });
    }

    @NonNull
    @Override
    protected ListenableFuture<ResourceBuilders.Resources> onTileResourcesRequest(
            @NonNull RequestBuilders.ResourcesRequest requestParams) {
        return CallbackToFutureAdapter.getFuture(completer -> {
            completer.set(new ResourceBuilders.Resources.Builder()
                    .setVersion(RESOURCES_VERSION)
                    .addIdToImageMapping(
                            RES_MIC,
                            new ResourceBuilders.ImageResource.Builder()
                                    .setAndroidResourceByResId(
                                            new ResourceBuilders.AndroidImageResourceByResId.Builder()
                                                    .setResourceId(R.drawable.ic_mic_tile)
                                                    .build())
                                    .build())
                    .build());
            return "idea-compact-tile-resources";
        });
    }
}
