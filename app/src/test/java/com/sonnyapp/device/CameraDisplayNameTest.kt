package com.sonnyapp.device

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraDisplayNameTest {
    @Test fun a7r2Aliases() {
        for (name in listOf("ILCE-7RM2", "Sony α7R II", "A7R2", "A7RⅡ", "Camera(ILCE-7RM2)")) {
            assertEquals("A7R2", cameraDisplayName(name, ""))
        }
        assertEquals("A7R2", cameraDisplayName("My Camera", "ILCE-7RM2"))
    }

    @Test fun preserveOtherModels() {
        for (name in listOf("ILCE-6300", "Sony α7R III", "ILCE-7RM3", "ILCE-7M2")) {
            assertEquals(name, cameraDisplayName(name, ""))
            assertEquals(name, cameraDisplayName("", name))
        }
    }
}
