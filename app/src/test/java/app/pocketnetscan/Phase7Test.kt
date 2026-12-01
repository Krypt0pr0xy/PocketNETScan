package app.pocketnetscan

import app.pocketnetscan.data.Csv
import app.pocketnetscan.data.DeviceNote
import app.pocketnetscan.data.BgImage
import app.pocketnetscan.data.FloorPlan
import app.pocketnetscan.data.HeatmapMath
import app.pocketnetscan.data.Material
import app.pocketnetscan.data.Measurement
import app.pocketnetscan.data.PlanStore
import app.pocketnetscan.data.Profile
import app.pocketnetscan.data.ProfileStore
import app.pocketnetscan.data.Snap
import app.pocketnetscan.data.SnapKind
import app.pocketnetscan.data.Wall
import app.pocketnetscan.net.Band
import app.pocketnetscan.net.FoundBy
import app.pocketnetscan.net.Host
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.WifiAp
import app.pocketnetscan.net.WifiMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class HeatmapTest {
    // 10 m x 5 m, a brick wall (6 dB) in the middle
    private val plan = FloorPlan("EG", walls = listOf(Wall(5f, 0f, 5f, 5f, Material.BRICK)),
        points = listOf(Measurement(2.5f, 2.5f, -45), Measurement(7.5f, 2.5f, -80)))

    @Test fun estimateAndWalls() {
        assertEquals(-45f, HeatmapMath.estimate(plan, 2.5f, 2.5f)!!, 0.01f)
        assertEquals(1, HeatmapMath.wallsBetween(2.5f, 2.5f, 7.5f, 2.5f, plan.walls))
        assertEquals(0, HeatmapMath.wallsBetween(1f, 2.5f, 4f, 2.5f, plan.walls))
        assertEquals(6f, HeatmapMath.lossBetween(2.5f, 2.5f, 7.5f, 2.5f, plan.walls), 0.01f)
        assertEquals(12f, HeatmapMath.lossBetween(2.5f, 2.5f, 7.5f, 2.5f, listOf(Wall(5f, 0f, 5f, 5f, Material.CONCRETE))), 0.01f)
        val left = HeatmapMath.estimate(plan, 4.5f, 2.5f)!!
        val right = HeatmapMath.estimate(plan, 5.5f, 2.5f)!!
        assertTrue("left $left right $right", left > right + 5)
        assertNull(HeatmapMath.estimate(plan.copy(points = emptyList()), 5f, 2.5f))
    }

    @Test fun grid() {
        val g = HeatmapMath.grid(plan, maxCells = 40, reach = 2f)!!
        assertEquals(1.5f, g.x0, 0.001f); assertEquals(-1f, g.y0, 0.001f)     // content bounds grown by 1 m
        assertEquals(0.175f, g.cell, 0.001f)                                    // 7 m / 40
        assertEquals(40, g.cols); assertEquals(40, g.rows)
        assertNull(g[0, 0])                                                     // far from every measurement
        assertNotNull(g[20, 5])                                                 // next to (2.5, 2.5)
        assertNull(HeatmapMath.grid(plan.copy(points = emptyList())))
    }

    @Test fun colours() {
        assertEquals(0xE76F51, HeatmapMath.color(-95f) and 0xFFFFFF)
        assertEquals(0x2EC4B6, HeatmapMath.color(-30f) and 0xFFFFFF)
        assertEquals(0xA0, HeatmapMath.color(-60f) ushr 24)
        assertEquals("sehr gut", HeatmapMath.quality(-50))
        assertEquals("kaum nutzbar", HeatmapMath.quality(-90))
    }

    @Test fun snapping() {
        val walls = listOf(Wall(1f, 1f, 5f, 1f))
        // onto a corner
        assertEquals(Snap(5f, 1f, SnapKind.CORNER), HeatmapMath.snapPoint(5.1f, 1.1f, walls, 0.3f, 0.25f))
        // onto the wall (T junction)
        assertEquals(Snap(3f, 1f, SnapKind.WALL), HeatmapMath.snapPoint(3.02f, 1.2f, walls, 0.3f, 0.25f))
        // free point: on the 25 cm grid
        assertEquals(Snap(2.25f, 3.5f, SnapKind.GRID), HeatmapMath.snapPoint(2.2f, 3.4f, walls, 0.3f, 0.25f))
        // almost horizontal from (2, 6): straight, length on the grid
        val h = HeatmapMath.snapPoint(5.38f, 6.2f, walls, 0.3f, 0.25f, from = 2f to 6f)
        assertEquals(SnapKind.AXIS, h.kind); assertEquals(5.5f, h.x, 0.001f); assertEquals(6f, h.y, 0.001f)
        // almost vertical from (3, 4) up towards the wall: ends exactly on it
        val v = HeatmapMath.snapPoint(3.1f, 1.15f, walls, 0.3f, 0.25f, from = 3f to 4f)
        assertEquals(SnapKind.WALL, v.kind); assertEquals(3f, v.x, 0.001f); assertEquals(1f, v.y, 0.001f)
        assertEquals(0f, HeatmapMath.distance(3f, 1f, walls[0]), 0.0001f)
    }

    @Test fun roomsShareWalls() {
        val a = HeatmapMath.room(0f, 0f, 4f, 3f, Material.BRICK)
        val ab = HeatmapMath.addWalls(a, HeatmapMath.room(4f, 0f, 7f, 3f, Material.LIGHT))
        assertEquals(7, ab.size)                                               // shared wall x=4 only once
        assertEquals(1, HeatmapMath.wallsBetween(2f, 1.5f, 5.5f, 1.5f, ab))
        // partly overlapping: only the new part is added
        val parts = HeatmapMath.subtract(Wall(2f, 0f, 9f, 0f), ab)
        assertEquals(listOf(Wall(7f, 0f, 9f, 0f)), parts)
    }

    @Test fun doors() {
        val w = listOf(Wall(0f, 0f, 4f, 0f, Material.CONCRETE))
        val d = HeatmapMath.insertDoor(w, 0, 2f, 0.1f)
        assertEquals(3, d.size)
        assertEquals(Material.DOOR, d[1].mat); assertEquals(0.9f, d[1].len, 0.001f); assertEquals(1.55f, d[1].x1, 0.001f)
        assertEquals(Material.CONCRETE, d[0].mat)
        // a door at the wall end stays inside the wall
        assertEquals(0f, HeatmapMath.insertDoor(w, 0, 0.1f, 0f)[0].x1, 0.001f)
        // between the rooms, a door lowers the loss from 12 to 3 dB
        assertEquals(3f, HeatmapMath.lossBetween(2f, -1f, 2f, 1f, d), 0.01f)
    }

    @Test fun editing() {
        val r = HeatmapMath.room(0f, 0f, 4f, 3f, Material.BRICK)
        // corner drag moves both walls at that corner
        val c = HeatmapMath.moveCorner(r, 4f, 3f, 5f, 3.5f)
        assertEquals(Wall(4f, 0f, 5f, 3.5f), c[1]); assertEquals(Wall(5f, 3.5f, 0f, 3f), c[2])
        // moving the right wall stretches top and bottom
        val m = HeatmapMath.moveWall(r, 1, 1f, 0f)
        assertEquals(Wall(0f, 0f, 5f, 0f), m[0]); assertEquals(Wall(5f, 0f, 5f, 3f), m[1]); assertEquals(Wall(5f, 3f, 0f, 3f), m[2])
        // typing the length of the top wall keeps the room rectangular
        val s = HeatmapMath.setLength(r, 0, 4.5f)
        assertEquals(4.5f, s[0].len, 0.001f); assertEquals(4.5f, s[2].len, 0.001f); assertEquals(3f, s[1].len, 0.001f)
        assertEquals(4.5f, s[1].x1, 0.001f); assertEquals(0f, s[3].x1, 0.001f)
        // a separate wall is not affected
        val two = r + Wall(10f, 0f, 10f, 3f)
        assertEquals(Wall(10f, 0f, 10f, 3f), HeatmapMath.setLength(two, 0, 6f)[4])
        // scale: drawn 4 m are really 8 m
        val p = HeatmapMath.scaled(FloorPlan("x", r, listOf(Measurement(1f, 1f, -50))), 2f)
        assertEquals(8f, p.walls[0].len, 0.001f); assertEquals(2f, p.points[0].x, 0.001f)
        assertEquals("4,50 m", HeatmapMath.meters(4.5f))
        // the other end can move instead: the left wall moves, the right one stays
        val l = HeatmapMath.setLength(r, 0, 5f, moveStart = true)
        assertEquals(-1f, l[0].x1, 0.001f); assertEquals(4f, l[0].x2, 0.001f); assertEquals(-1f, l[3].x1, 0.001f); assertEquals(4f, l[1].x1, 0.001f)
        assertEquals(true, HeatmapMath.endIsRightOrDown(r[0])); assertEquals(false, HeatmapMath.endIsRightOrDown(r[2]))
        assertEquals(true, HeatmapMath.endIsRightOrDown(r[1])); assertEquals(false, HeatmapMath.endIsRightOrDown(r[3]))
    }

    @Test fun typedLengths() {
        assertEquals(4.5f, HeatmapMath.parseLength("4,5")!!, 1e-4f)
        assertEquals(4.5f, HeatmapMath.parseLength(" 4.5 m")!!, 1e-4f)
        assertEquals(4.5f, HeatmapMath.parseLength("450 cm")!!, 1e-4f)
        assertEquals(0.9f, HeatmapMath.parseLength("900mm")!!, 1e-4f)
        assertEquals(null, HeatmapMath.parseLength("abc")); assertEquals(null, HeatmapMath.parseLength("0")); assertEquals(null, HeatmapMath.parseLength(""))
    }

    @Test fun storeRoundTripAndOldFormat() {
        val dir = Files.createTempDirectory("plans").toFile()
        val s = PlanStore(dir)
        val p = plan.copy(image = BgImage("a.jpg", 1f, 2f, 15f, 0.7f, 0.4f))
        s.save(p)
        val back = s.load("EG")!!
        assertEquals(p.walls, back.walls)
        assertEquals(p.points.map { it.rssi }, back.points.map { it.rssi })
        assertEquals(p.image, back.image)
        assertEquals(listOf("EG"), s.list())
        assertTrue(s.rename("EG", "OG")); assertEquals(listOf("OG"), s.list())
        s.delete("OG"); assertEquals(emptyList<String>(), s.list())
        // plans of version 1.0 (plan width = 1.0, one loss for all walls) become 12 m wide
        val old = FloorPlan.fromJson("""{"name":"Alt","height":1.4,"wallLoss":10.0,"walls":[[0.5,0.0,0.5,1.0]],"points":[{"x":0.25,"y":0.5,"rssi":-50}]}""")
        assertEquals(Wall(6f, 0f, 6f, 12f, Material.CONCRETE), old.walls[0])
        assertEquals(3f, old.points[0].x, 0.001f)
        dir.deleteRecursively()
    }
}

class ProfileCsvTest {
    @Test fun profiles() {
        val f = File.createTempFile("profiles", ".json")
        val store = ProfileStore(f)
        val p = Profile("Kunde A", "Rack im Keller", "10.1.2.50", 24, "10.1.2.1", "10.1.2.1", 20, "geheim",
            listOf(DeviceNote("aa:bb:cc:dd:ee:ff", "Core-Switch", "Port 48 = Uplink")))
        store.save(ProfileStore.Data(listOf(p), "Kunde A"))
        val d = store.load()
        assertEquals("Kunde A", d.active)
        assertEquals(p, d.profiles.single())
        val h = Host(Ipv4.parse("10.1.2.2")!!, 1, FoundBy.PING, mac = "AA:BB:CC:DD:EE:FF")
        assertEquals("Core-Switch", p.noteFor(h)?.name)
        f.delete()
        assertEquals(ProfileStore.Data(), ProfileStore(File("/nonexistent/x.json")).load())
    }

    @Test fun csv() {
        val t = Csv.table(listOf("a", "b"), listOf(listOf("x;y", "say \"hi\""), listOf(1, null)))
        assertEquals("﻿a;b\r\n\"x;y\";\"say \"\"hi\"\"\"\r\n1;\r\n", t)
        val w = Csv.wifi(listOf(WifiAp("Büro", "aa:bb:cc:00:00:01", -50, 2437, 2437, 20, "[RSN-PSK-CCMP]", 6, true))) { "Vendor" }
        assertTrue(w.contains("Büro;aa:bb:cc:00:00:01;Vendor;-50;6;2,4 GHz;20;WiFi 6 (ax);WPA2;;ja"))
    }

    @Test fun channelRecommendation() {
        // busy channel 1 and 6, free 11
        val aps = listOf(WifiAp("a", "1", -40, 2412, 2412, 20, "", 4), WifiAp("b", "2", -50, 2437, 2437, 20, "", 4), WifiAp("c", "3", -55, 2442, 2442, 20, "", 4))
        val best = WifiMath.recommend(aps, Band.GHZ_2_4)
        assertTrue("best ${best.first()}", best.first().first in setOf(11, 13))   // both untouched
        assertTrue(best.last().first == 1 || best.last().first == 6)
        assertEquals(36, WifiMath.recommend(emptyList(), Band.GHZ_5).first().first)
    }
}
