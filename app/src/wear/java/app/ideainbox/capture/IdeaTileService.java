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
    private static final String RESOURCES_VERSION = "1";

    @NonNull
    @Override
    protected ListenableFuture<TileBuilders.Tile> onTileRequest(
            @NonNull RequestBuilders.TileRequest requestParams) {
        return CallbackToFutureAdapter.getFuture(completer -> {
            int queued = Delivery.queue(this).length;
            boolean relay = Vault.prefs(this).getBoolean("relay", false);
            String subText = queued > 0
                    ? queued + (queued == 1 ? " note queued" : " notes queued")
                    : (relay ? "Phone sync active" : "Offline · Local save");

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

            LayoutElementBuilders.LayoutElement header = new LayoutElementBuilders.Text.Builder()
                    .setText("IDEA INBOX")
                    .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                            .setSize(DimensionBuilders.sp(11f))
                            .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                            .setColor(ColorBuilders.argb(0xFF93B8AD))
                            .build())
                    .build();

            LayoutElementBuilders.LayoutElement recordPill = new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.dp(154f))
                    .setHeight(DimensionBuilders.dp(58f))
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setClickable(new ModifiersBuilders.Clickable.Builder()
                                    .setId("record_now")
                                    .setOnClick(launchRecord)
                                    .build())
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(0xFF98E6CE))
                                    .setCorner(new ModifiersBuilders.Corner.Builder()
                                            .setRadius(DimensionBuilders.dp(29f))
                                            .build())
                                    .build())
                            .setSemantics(new ModifiersBuilders.Semantics.Builder()
                                    .setContentDescription("Record voice idea")
                                    .build())
                            .build())
                    .addContent(new LayoutElementBuilders.Text.Builder()
                            .setText("●  Record Idea")
                            .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                    .setSize(DimensionBuilders.sp(16f))
                                    .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                                    .setColor(ColorBuilders.argb(0xFF04241C))
                                    .build())
                            .build())
                    .build();

            LayoutElementBuilders.LayoutElement statusChip = new LayoutElementBuilders.Box.Builder()
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setClickable(new ModifiersBuilders.Clickable.Builder()
                                    .setId("open_setup")
                                    .setOnClick(launchSetup)
                                    .build())
                            .setPadding(new ModifiersBuilders.Padding.Builder()
                                    .setStart(DimensionBuilders.dp(12f))
                                    .setEnd(DimensionBuilders.dp(12f))
                                    .setTop(DimensionBuilders.dp(6f))
                                    .setBottom(DimensionBuilders.dp(6f))
                                    .build())
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(0xFF0A2E25))
                                    .setCorner(new ModifiersBuilders.Corner.Builder()
                                            .setRadius(DimensionBuilders.dp(14f))
                                            .build())
                                    .build())
                            .build())
                    .addContent(new LayoutElementBuilders.Text.Builder()
                            .setText(subText)
                            .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                    .setSize(DimensionBuilders.sp(11.5f))
                                    .setColor(ColorBuilders.argb(0xFFD7EEE9))
                                    .build())
                            .build())
                    .build();

            LayoutElementBuilders.Spacer gapTop = new LayoutElementBuilders.Spacer.Builder()
                    .setHeight(DimensionBuilders.dp(10f))
                    .build();
            LayoutElementBuilders.Spacer gapBottom = new LayoutElementBuilders.Spacer.Builder()
                    .setHeight(DimensionBuilders.dp(10f))
                    .build();

            LayoutElementBuilders.Column column = new LayoutElementBuilders.Column.Builder()
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .addContent(header)
                    .addContent(gapTop)
                    .addContent(recordPill)
                    .addContent(gapBottom)
                    .addContent(statusChip)
                    .build();

            LayoutElementBuilders.Box root = new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.expand())
                    .setHeight(DimensionBuilders.expand())
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(0xFF031914))
                                    .build())
                            .build())
                    .addContent(column)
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
                    .build());
            return "idea-tile-resources";
        });
    }
}
