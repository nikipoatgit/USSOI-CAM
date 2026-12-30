package com.github.nikipo.ussoi.media.stream;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import ussoi.v1.CameraTile;
import ussoi.v1.CameraView;
import ussoi.v1.ViewLayout;

/**
 * Where each camera is in the joined picture, and how often it is drawn. Without Android code, so tests can use it.
 * {@code StreamState.tiles} and {@link PictureComposer} both use it, so what is reported is what is drawn.
 */
final class PictureLayout {
    /** How hot the phone is. The hotter, the fewer pictures the tiles get. */
    enum Heat {
        NORMAL,
        /** Small tiles are slowed down. */
        HOT,
        /** The large ones too. */
        VERY_HOT
    }

    /** Frames per second at most, for a small tile, and for any tile that heat slows down. */
    private static final int SMALL_FPS = 15;
    private static final int SMALL_HOT_FPS = 5;
    private static final int LARGE_HOT_FPS = 10;

    private PictureLayout() {
    }

    /**
     * Places the cameras of a view.
     * @param view has at least one camera
     * @param width of the whole picture in pixels, an even number
     * @param height of the whole picture in pixels, an even number
     * @return one tile for each camera, in the order of the view
     */
    static List<CameraTile> tilesFor(CameraView view, int width, int height) {
        List<String> ids = view.getCameraIdsList();
        int count = ids.size();
        List<CameraTile> tiles = new ArrayList<>();
        if (count == 1) {
            addRow(tiles, ids, 1, width, 0, width, height);
        } else if (view.getLayout() == ViewLayout.VIEW_LAYOUT_ONE_LARGE) {
            addOneLarge(tiles, ids, width, height);
        } else if (view.getLayout() == ViewLayout.VIEW_LAYOUT_SIDE_BY_SIDE && count > 2) {
            int largeHeight = even(height * 2 / 3);
            addRow(tiles, ids, 2, width, 0, even(width / 2), largeHeight);
            addRow(tiles, ids, count - 2, width, largeHeight, even(width / 4), height - largeHeight);
        } else {
            int rows = (count + 1) / 2;
            int tileHeight = even(height / rows);
            for (int row = 0; row < rows; row++) {
                addRow(tiles, ids, Math.min(2, count - row * 2), width, row * tileHeight, even(width / 2), tileHeight);
            }
        }
        return tiles;
    }

    /**
     * How many pictures a second each tile gets. A small one gets fewer. A single camera is never slowed down.
     * @param tiles from {@link #tilesFor}
     * @param fps of the whole picture
     * @return in the order of {@code tiles}
     */
    static int[] ratesFor(List<CameraTile> tiles, int fps, Heat heat) {
        int largest = 0;
        for (CameraTile tile : tiles) largest = Math.max(largest, area(tile));
        boolean allEqual = tiles.size() > 1;
        for (CameraTile tile : tiles) allEqual &= area(tile) == largest;

        boolean slowLarge = heat == Heat.VERY_HOT && tiles.size() > 1 || heat == Heat.HOT && allEqual;
        int[] rates = new int[tiles.size()];
        for (int i = 0; i < rates.length; i++) {
            int limit = fps;
            if (area(tiles.get(i)) < largest / 2) limit = heat == Heat.NORMAL ? SMALL_FPS : SMALL_HOT_FPS;
            else if (slowLarge) limit = LARGE_HOT_FPS;
            rates[i] = Math.min(fps, limit);
        }
        return rates;
    }

    /** Whether heat takes pictures away from any tile, for {@code StreamState.reduced_by_phone}. */
    static boolean isReduced(List<CameraTile> tiles, int fps, Heat heat) {
        return !Arrays.equals(ratesFor(tiles, fps, heat), ratesFor(tiles, fps, Heat.NORMAL));
    }

    /**
     * The part of a tile that a camera covers when it keeps its shape. It is in the middle, with black beside it.
     * @param width of the camera's picture; only its relation to {@code height} matters
     */
    static CameraTile fit(CameraTile tile, int width, int height) {
        double scale = Math.min((double) tile.getWidth() / width, (double) tile.getHeight() / height);
        int fittedWidth = nearestEven(width * scale);
        int fittedHeight = nearestEven(height * scale);
        return tile.toBuilder().setX(tile.getX() + (tile.getWidth() - fittedWidth) / 2)
                .setY(tile.getY() + (tile.getHeight() - fittedHeight) / 2)
                .setWidth(fittedWidth).setHeight(fittedHeight).build();
    }

    /** The large one takes three quarters of the width. The others are one below the other at its right. */
    private static void addOneLarge(List<CameraTile> tiles, List<String> ids, int width, int height) {
        int small = ids.size() - 1;
        int largeWidth = even(width * 3 / 4);
        int smallHeight = even(height / 3);
        int top = even((height - small * smallHeight) / 2);
        tiles.add(tile(ids.get(0), 0, 0, largeWidth, height));
        for (int i = 0; i < small; i++) {
            tiles.add(tile(ids.get(i + 1), largeWidth, top + i * smallHeight, width - largeWidth, smallHeight));
        }
    }

    /** Adds the next {@code count} cameras as a row of tiles of one size, in the middle of the picture. */
    private static void addRow(List<CameraTile> tiles, List<String> ids, int count, int width, int y,
                               int tileWidth, int tileHeight) {
        int left = even((width - count * tileWidth) / 2);
        for (int i = 0; i < count; i++) {
            tiles.add(tile(ids.get(tiles.size()), left + i * tileWidth, y, tileWidth, tileHeight));
        }
    }

    private static CameraTile tile(String cameraId, int x, int y, int width, int height) {
        return CameraTile.newBuilder().setCameraId(cameraId).setX(x).setY(y).setWidth(width).setHeight(height).build();
    }

    private static int area(CameraTile tile) {
        return tile.getWidth() * tile.getHeight();
    }

    /** Encoders want even numbers. */
    private static int even(int value) {
        return value / 2 * 2;
    }

    private static int nearestEven(double value) {
        return Math.max(2, (int) Math.round(value / 2) * 2);
    }
}
