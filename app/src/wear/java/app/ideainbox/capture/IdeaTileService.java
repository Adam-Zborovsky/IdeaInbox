package app.ideainbox.capture;

import androidx.annotation.NonNull;
import androidx.concurrent.futures.CallbackToFutureAdapter;
import androidx.wear.protolayout.ActionBuilders;
import androidx.wear.protolayout.ColorBuilders;
import androidx.wear.protolayout.DimensionBuilders;
import androidx.wear.protolayout.LayoutElementBuilders;
import androidx.wear.protolayout.ModifiersBuilders;
import androidx.wear.protolayout.ResourceBuilders;
import androidx.wear.protolayout.TimelineBuilders;
import androidx.wear.tiles.RequestBuilders;
import androidx.wear.tiles.TileBuilders;
import androidx.wear.tiles.TileService;
import com.google.common.util.concurrent.ListenableFuture;

public class IdeaTileService extends TileService {
    private static final String RESOURCES_VERSION = "2";
    private static final String RES_MIC = "mic_glyph";

    @NonNull
    @Override
    protected ListenableFuture<TileBuilders.Tile> onTileRequest(
            @NonNull RequestBuilders.TileRequest requestParams) {
        return CallbackToFutureAdapter.getFuture(completer -> {
            int queued = Delivery.queue(this).length;
            boolean relay = Vault.prefs(this).getBoolean("relay", false);
            int delaySec = Vault.recordDelaySec(this);

            String topStatus = queued > 0
                    ? (queued == 1 ? "1 queued" : queued + " queued")
                    : (relay ? "Sync active" : "Local save");
            int statusDotColor = queued > 0 ? 0xFFF5CC7E : (relay ? 0xFF98E6CE : 0xFF93B8AD);
            String caption = delaySec > 0 ? "Capture · " + delaySec + "s timer" : "Instant capture";

            ActionBuilders.LaunchAction launchRecord = new ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(new ActionBuilders.AndroidActivity.Builder()
                            .setPackageName(getPackageName())
                            .setClassName(Capture.class.getName())
                            .addKeyToExtraMapping("instant_record", ActionBuilders.booleanExtra(true))
                            .build())
                    .build();

            ActionBuilders.LaunchAction launchSetup = new ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(new ActionBuilders.AndroidActivity.Builder()
                            .setPackageName(getPackageName())
                            .setClassName(Capture.class.getName())
                            .addKeyToExtraMapping("open_setup", ActionBuilders.booleanExtra(true))
                            .build())
                    .build();

            // Top inset status capsule (taps open Watch Settings directly)
            LayoutElementBuilders.LayoutElement statusDot = new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.dp(6f))
                    .setHeight(DimensionBuilders.dp(6f))
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(statusDotColor))
                                    .setCorner(new ModifiersBuilders.Corner.Builder()
                                            .setRadius(DimensionBuilders.dp(3f))
                                            .build())
                                    .build())
                            .build())
                    .build();

            LayoutElementBuilders.LayoutElement statusCapsule = new LayoutElementBuilders.Row.Builder()
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setClickable(new ModifiersBuilders.Clickable.Builder()
                                    .setId("tile_settings")
                                    .setOnClick(launchSetup)
                                    .build())
                            .setPadding(new ModifiersBuilders.Padding.Builder()
                                    .setStart(DimensionBuilders.dp(10f))
                                    .setEnd(DimensionBuilders.dp(10f))
                                    .setTop(DimensionBuilders.dp(4f))
                                    .setBottom(DimensionBuilders.dp(4f))
                                    .build())
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(0xFF052019))
                                    .setCorner(new ModifiersBuilders.Corner.Builder()
                                            .setRadius(DimensionBuilders.dp(12f))
                                            .build())
                                    .build())
                            .setBorder(new ModifiersBuilders.Border.Builder()
                                    .setWidth(DimensionBuilders.dp(1f))
                                    .setColor(ColorBuilders.argb(0xFF174E3F))
                                    .build())
                            .build())
                    .addContent(statusDot)
                    .addContent(new LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(5f)).build())
                    .addContent(new LayoutElementBuilders.Text.Builder()
                            .setText(topStatus)
                            .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                    .setSize(DimensionBuilders.sp(11f))
                                    .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                                    .setColor(ColorBuilders.argb(0xFFD7EEE9))
                                    .build())
                            .build())
                    .build();

            // Center concentric glowing Mint Mic Pod (hardware widget aesthetic)
            LayoutElementBuilders.LayoutElement innerMicCircle = new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.dp(60f))
                    .setHeight(DimensionBuilders.dp(60f))
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(0xFF98E6CE))
                                    .setCorner(new ModifiersBuilders.Corner.Builder()
                                            .setRadius(DimensionBuilders.dp(30f))
                                            .build())
                                    .build())
                            .build())
                    .addContent(new LayoutElementBuilders.Image.Builder()
                            .setResourceId(RES_MIC)
                            .setWidth(DimensionBuilders.dp(28f))
                            .setHeight(DimensionBuilders.dp(28f))
                            .setColorFilter(new LayoutElementBuilders.ColorFilter.Builder()
                                    .setTint(ColorBuilders.argb(0xFF04241C))
                                    .build())
                            .build())
                    .build();

            LayoutElementBuilders.LayoutElement outerMicHalo = new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.dp(74f))
                    .setHeight(DimensionBuilders.dp(74f))
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setClickable(new ModifiersBuilders.Clickable.Builder()
                                    .setId("record_pod")
                                    .setOnClick(launchRecord)
                                    .build())
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(0xFF103D31))
                                    .setCorner(new ModifiersBuilders.Corner.Builder()
                                            .setRadius(DimensionBuilders.dp(37f))
                                            .build())
                                    .build())
                            .setBorder(new ModifiersBuilders.Border.Builder()
                                    .setWidth(DimensionBuilders.dp(1.5f))
                                    .setColor(ColorBuilders.argb(0xFF28735E))
                                    .build())
                            .setSemantics(new ModifiersBuilders.Semantics.Builder()
                                    .setContentDescription("Record voice idea")
                                    .build())
                            .build())
                    .addContent(innerMicCircle)
                    .build();

            LayoutElementBuilders.LayoutElement bottomCaption = new LayoutElementBuilders.Text.Builder()
                    .setText(caption)
                    .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                            .setSize(DimensionBuilders.sp(12f))
                            .setWeight(LayoutElementBuilders.FONT_WEIGHT_NORMAL)
                            .setColor(ColorBuilders.argb(0xFF93B8AD))
                            .build())
                    .build();

            // Concentric circular widget card inset from watch bezel
            LayoutElementBuilders.LayoutElement widgetCard = new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.dp(174f))
                    .setHeight(DimensionBuilders.dp(174f))
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(0xFF07261E))
                                    .setCorner(new ModifiersBuilders.Corner.Builder()
                                            .setRadius(DimensionBuilders.dp(87f))
                                            .build())
                                    .build())
                            .setBorder(new ModifiersBuilders.Border.Builder()
                                    .setWidth(DimensionBuilders.dp(1f))
                                    .setColor(ColorBuilders.argb(0xFF164B3D))
                                    .build())
                            .build())
                    .addContent(new LayoutElementBuilders.Column.Builder()
                            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                            .addContent(statusCapsule)
                            .addContent(new LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(9f)).build())
                            .addContent(outerMicHalo)
                            .addContent(new LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(8f)).build())
                            .addContent(bottomCaption)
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
                    .addContent(widgetCard)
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
            return "idea-tile-request";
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
            return "idea-tile-resources";
        });
    }
}
