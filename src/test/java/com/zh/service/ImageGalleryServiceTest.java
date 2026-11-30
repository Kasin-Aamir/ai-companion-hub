package com.zh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ImageGalleryService 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class ImageGalleryServiceTest {

    @Test
    @DisplayName("合法相对路径（日期目录/白名单文件名）通过")
    void validPath() {
        assertTrue(ImageGalleryService.isValidRelative("20261104/gen_1730000000000.jpg"));
        assertTrue(ImageGalleryService.isValidRelative("20261104/a-b_C1.png"));
        assertTrue(ImageGalleryService.isValidRelative("20261104/x.jpeg"));
    }

    @Test
    @DisplayName("路径穿越/非法字符一律拒绝")
    void rejectTraversal() {
        assertFalse(ImageGalleryService.isValidRelative("../secret.jpg"));
        assertFalse(ImageGalleryService.isValidRelative("20261104/../../etc/passwd"));
        assertFalse(ImageGalleryService.isValidRelative("20261104/bad name.jpg"));
        assertFalse(ImageGalleryService.isValidRelative("20261104/x.txt"));
        assertFalse(ImageGalleryService.isValidRelative("20261104/a/b.jpg"));
        assertFalse(ImageGalleryService.isValidRelative("no-slash.jpg"));
        assertFalse(ImageGalleryService.isValidRelative("20261104/"));
        assertFalse(ImageGalleryService.isValidRelative("/gen.jpg"));
        assertFalse(ImageGalleryService.isValidRelative(""));
        assertFalse(ImageGalleryService.isValidRelative(null));
    }
}
