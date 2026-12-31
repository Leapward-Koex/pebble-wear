package org.pebbleos.wear;

import androidx.wear.tiles.TileService;
import androidx.wear.tiles.TileBuilders;
import androidx.wear.tiles.RequestBuilders;
import androidx.wear.protolayout.*;
import com.google.common.util.concurrent.*;
import static androidx.wear.protolayout.DimensionBuilders.*;

/** A launch surface that never starts native firmware merely to render a tile. */
public final class PebbleTileService extends TileService {
    private static final String VERSION = "3";
    private static final String WATCH = "pebble";

    @Override protected ListenableFuture<TileBuilders.Tile> onTileRequest(RequestBuilders.TileRequest request) {
        var open = new ActionBuilders.LaunchAction.Builder().setAndroidActivity(
                new ActionBuilders.AndroidActivity.Builder().setPackageName(getPackageName())
                        .setClassName(MainActivity.class.getName()).build()).build();
        var button = new LayoutElementBuilders.Box.Builder().setWidth(dp(132)).setHeight(dp(48))
                .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                        .setBackground(new ModifiersBuilders.Background.Builder()
                                .setColor(ColorBuilders.argb(getColor(R.color.pebble_dark_primary)))
                                .setCorner(new ModifiersBuilders.Corner.Builder().setRadius(dp(24)).build())
                                .build()).build())
                .addContent(new LayoutElementBuilders.Text.Builder().setText(getString(R.string.tile_open))
                        .setMaxLines(2)
                        .setFontStyle(new LayoutElementBuilders.FontStyle.Builder().setSize(sp(16))
                                .setColor(ColorBuilders.argb(getColor(R.color.pebble_dark_on_primary))).build()).build()).build();
        var content = new LayoutElementBuilders.Column.Builder()
                .addContent(new LayoutElementBuilders.Image.Builder().setResourceId(WATCH)
                        .setWidth(dp(48)).setHeight(dp(48)).build())
                .addContent(new LayoutElementBuilders.Spacer.Builder().setHeight(dp(14)).build())
                .addContent(button).build();
        var root = new LayoutElementBuilders.Box.Builder().setWidth(expand()).setHeight(expand())
                .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                        .setBackground(new ModifiersBuilders.Background.Builder()
                                .setColor(ColorBuilders.argb(getColor(R.color.pebble_dark_background))).build())
                        .setClickable(new ModifiersBuilders.Clickable.Builder()
                                .setId("open-pebble").setOnClick(open).build())
                        .setSemantics(new ModifiersBuilders.Semantics.Builder()
                                .setContentDescription(getString(R.string.tile_open_description)).build()).build())
                .addContent(content).build();
        var timeline = new TimelineBuilders.Timeline.Builder().addTimelineEntry(
                new TimelineBuilders.TimelineEntry.Builder().setLayout(
                        new LayoutElementBuilders.Layout.Builder().setRoot(root).build()).build()).build();
        return Futures.immediateFuture(new TileBuilders.Tile.Builder().setResourcesVersion(VERSION)
                .setTileTimeline(timeline).build());
    }

    @Override protected ListenableFuture<ResourceBuilders.Resources> onTileResourcesRequest(
            RequestBuilders.ResourcesRequest request) {
        var watch = new ResourceBuilders.ImageResource.Builder()
                .setAndroidResourceByResId(new ResourceBuilders.AndroidImageResourceByResId.Builder()
                        .setResourceId(R.drawable.brand_pixels).build()).build();
        return Futures.immediateFuture(new ResourceBuilders.Resources.Builder().setVersion(VERSION)
                .addIdToImageMapping(WATCH, watch).build());
    }
}
