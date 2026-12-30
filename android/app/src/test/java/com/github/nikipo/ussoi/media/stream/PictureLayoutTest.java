package com.github.nikipo.ussoi.media.stream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static ussoi.v1.ViewLayout.VIEW_LAYOUT_EQUAL;
import static ussoi.v1.ViewLayout.VIEW_LAYOUT_ONE_LARGE;
import static ussoi.v1.ViewLayout.VIEW_LAYOUT_SIDE_BY_SIDE;
import static ussoi.v1.ViewLayout.VIEW_LAYOUT_UNSPECIFIED;

import com.github.nikipo.ussoi.media.stream.PictureLayout.Heat;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import ussoi.v1.CameraTile;
import ussoi.v1.CameraView;
import ussoi.v1.ViewLayout;

/** The expected places and rates are the output of {@code web/mock-phone/layout.js}. */
public class PictureLayoutTest {
    private static final List<String> IDS = Arrays.asList("a", "b", "c", "d");

    private static List<CameraTile> tiles(int width, int height, ViewLayout layout, int count) {
        CameraView view = CameraView.newBuilder().addAllCameraIds(IDS.subList(0, count)).setLayout(layout).build();
        return PictureLayout.tilesFor(view, width, height);
    }

    private static String text(CameraTile t) {
        return t.getX() + "," + t.getY() + "," + t.getWidth() + "," + t.getHeight();
    }

    /** @param expected x,y,width,height of each tile */
    private static void check(int width, int height, ViewLayout layout, String expected) {
        int count = expected.split(" ").length;
        List<CameraTile> tiles = tiles(width, height, layout, count);
        assertEquals(expected, tiles.stream().map(PictureLayoutTest::text).collect(Collectors.joining(" ")));
        assertEquals(IDS.subList(0, count), tiles.stream().map(CameraTile::getCameraId).collect(Collectors.toList()));
    }

    private static int[] rates(ViewLayout layout, int count, Heat heat) {
        return PictureLayout.ratesFor(tiles(1280, 720, layout, count), 30, heat);
    }

    @Test
    public void oneCameraFillsThePicture() {
        for (ViewLayout layout : new ViewLayout[]{VIEW_LAYOUT_UNSPECIFIED, VIEW_LAYOUT_EQUAL, VIEW_LAYOUT_ONE_LARGE,
                VIEW_LAYOUT_SIDE_BY_SIDE}) {
            check(1280, 720, layout, "0,0,1280,720");
        }
    }

    @Test
    public void equal() {
        check(1280, 720, VIEW_LAYOUT_EQUAL, "0,0,640,720 640,0,640,720");
        check(1280, 720, VIEW_LAYOUT_EQUAL, "0,0,640,360 640,0,640,360 320,360,640,360");
        check(1280, 720, VIEW_LAYOUT_UNSPECIFIED, "0,0,640,360 640,0,640,360 0,360,640,360 640,360,640,360");
        check(854, 480, VIEW_LAYOUT_EQUAL, "0,0,426,240 426,0,426,240 214,240,426,240");
        check(640, 362, VIEW_LAYOUT_EQUAL, "0,0,320,180 320,0,320,180 0,180,320,180 320,180,320,180");
    }

    @Test
    public void oneLarge() {
        check(1280, 720, VIEW_LAYOUT_ONE_LARGE, "0,0,960,720 960,240,320,240");
        check(1280, 720, VIEW_LAYOUT_ONE_LARGE, "0,0,960,720 960,120,320,240 960,360,320,240");
        check(1280, 720, VIEW_LAYOUT_ONE_LARGE, "0,0,960,720 960,0,320,240 960,240,320,240 960,480,320,240");
        check(854, 480, VIEW_LAYOUT_ONE_LARGE, "0,0,640,480 640,80,214,160 640,240,214,160");
        check(640, 362, VIEW_LAYOUT_ONE_LARGE, "0,0,480,362 480,0,160,120 480,120,160,120 480,240,160,120");
    }

    @Test
    public void sideBySide() {
        check(1280, 720, VIEW_LAYOUT_SIDE_BY_SIDE, "0,0,640,720 640,0,640,720");
        check(1280, 720, VIEW_LAYOUT_SIDE_BY_SIDE, "0,0,640,480 640,0,640,480 480,480,320,240");
        check(1280, 720, VIEW_LAYOUT_SIDE_BY_SIDE, "0,0,640,480 640,0,640,480 320,480,320,240 640,480,320,240");
        check(854, 480, VIEW_LAYOUT_SIDE_BY_SIDE, "0,0,426,320 426,0,426,320 214,320,212,160 426,320,212,160");
        check(640, 362, VIEW_LAYOUT_SIDE_BY_SIDE, "0,0,320,240 320,0,320,240 240,240,160,122");
    }

    @Test
    public void smallTilesAreSlowedDownFirst() {
        assertArrayEquals(new int[]{30, 15, 15, 15}, rates(VIEW_LAYOUT_ONE_LARGE, 4, Heat.NORMAL));
        assertArrayEquals(new int[]{30, 5, 5, 5}, rates(VIEW_LAYOUT_ONE_LARGE, 4, Heat.HOT));
        assertArrayEquals(new int[]{10, 5, 5, 5}, rates(VIEW_LAYOUT_ONE_LARGE, 4, Heat.VERY_HOT));
        assertArrayEquals(new int[]{30, 30, 5}, rates(VIEW_LAYOUT_SIDE_BY_SIDE, 3, Heat.HOT));
    }

    @Test
    public void tilesOfOneSizeAreSlowedDownTogether() {
        assertArrayEquals(new int[]{30, 30, 30, 30}, rates(VIEW_LAYOUT_EQUAL, 4, Heat.NORMAL));
        assertArrayEquals(new int[]{10, 10, 10, 10}, rates(VIEW_LAYOUT_EQUAL, 4, Heat.HOT));
        assertArrayEquals(new int[]{10, 10, 10, 10}, rates(VIEW_LAYOUT_EQUAL, 4, Heat.VERY_HOT));
    }

    @Test
    public void aSingleCameraIsNeverSlowedDown() {
        for (Heat heat : Heat.values()) {
            assertArrayEquals(new int[]{30}, rates(VIEW_LAYOUT_ONE_LARGE, 1, heat));
            assertFalse(PictureLayout.isReduced(tiles(1280, 720, VIEW_LAYOUT_EQUAL, 1), 30, heat));
        }
    }

    @Test
    public void reducedOnlyWhenHeatTakesPicturesAway() {
        List<CameraTile> tiles = tiles(1280, 720, VIEW_LAYOUT_ONE_LARGE, 2);
        assertFalse(PictureLayout.isReduced(tiles, 30, Heat.NORMAL));
        assertTrue(PictureLayout.isReduced(tiles, 30, Heat.HOT));
        assertFalse(PictureLayout.isReduced(tiles, 5, Heat.VERY_HOT));
    }

    @Test
    public void aSlowTileGetsItsShareOfTheCameraFrames() {
        for (int rate : new int[]{5, 10, 15, 30}) {
            FpsLimiter limiter = new FpsLimiter(rate);
            int accepted = 0;
            for (int i = 0; i < 300; i++) if (limiter.accept(1_000_000_000L + i * 1_000_000_000L / 30)) accepted++;
            assertEquals(10 * rate, accepted, 1); // the first one may count extra
        }
    }

    @Test
    public void aCameraKeepsItsShapeInTheMiddleOfItsTile() {
        CameraTile tile = CameraTile.newBuilder().setCameraId("a").setX(640).setY(100).setWidth(640).setHeight(720)
                .build();
        assertEquals("640,280,640,360", text(PictureLayout.fit(tile, 1920, 1080)));
        assertEquals("640,220,640,480", text(PictureLayout.fit(tile, 640, 480)));
        assertEquals("640,100,640,720", text(PictureLayout.fit(tile, 640, 720)));
        assertEquals("760,100,400,720", text(PictureLayout.fit(tile, 100, 180)));
    }
}
