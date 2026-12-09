package com.zh.tts;

import com.zh.config.TtsProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * TtsService 单测（PLAN §5.10）：mock 三个引擎，验证 ttsMode 路由、异常吞噬、文本清洗
 */
class TtsServiceTest {

    private TtsProperties props;
    private CloudApiTtsEngine cloud;
    private LocalHttpTtsEngine local;
    private PresetMappingTtsEngine preset;
    private TtsService service;

    @BeforeEach
    void setUp() {
        props = new TtsProperties();
        cloud = mock(CloudApiTtsEngine.class);
        local = mock(LocalHttpTtsEngine.class);
        preset = mock(PresetMappingTtsEngine.class);
        service = new TtsService(props, cloud, local, preset);
    }

    @Test
    @DisplayName("ttsMode=cloud 路由到云端引擎")
    void route_cloud() {
        props.setMode("cloud");
        when(cloud.synthesize(any())).thenReturn("/tmp/a.mp3");
        assertEquals("/tmp/a.mp3", service.synthesize("你好"));
        verify(cloud).synthesize(any());
        verifyNoInteractions(local, preset);
    }

    @Test
    @DisplayName("ttsMode=local 路由到本地引擎")
    void route_local() {
        props.setMode("local");
        when(local.synthesize(any())).thenReturn("/tmp/b.mp3");
        assertEquals("/tmp/b.mp3", service.synthesize("你好"));
        verify(local).synthesize(any());
        verifyNoInteractions(cloud, preset);
    }

    @Test
    @DisplayName("ttsMode=preset 路由到预设映射装饰器")
    void route_preset() {
        props.setMode("preset");
        when(preset.synthesize(any())).thenReturn("/tmp/c.mp3");
        assertEquals("/tmp/c.mp3", service.synthesize("你好"));
        verify(preset).synthesize(any());
        verifyNoInteractions(cloud, local);
    }

    @Test
    @DisplayName("未知 ttsMode / null 回落 cloud（配置写错也不至于彻底没声音）")
    void route_unknownFallsBackCloud() {
        props.setMode("gpt-sovits-xxx");
        when(cloud.synthesize(any())).thenReturn(null);
        assertNull(service.synthesize("你好"));
        verify(cloud).synthesize(any());

        props.setMode(null);
        service.synthesize("你好");
        verify(cloud, times(2)).synthesize(any());
    }

    @Test
    @DisplayName("引擎返回 null → service 返回 null（调用方降级纯文本）")
    void engineNull_passesThrough() {
        props.setMode("cloud");
        when(cloud.synthesize(any())).thenReturn(null);
        assertNull(service.synthesize("你好"));
    }

    @Test
    @DisplayName("引擎抛异常 → service 返回 null 且不向上抛（死命令）")
    void engineThrows_swallowed() {
        props.setMode("cloud");
        when(cloud.synthesize(any())).thenThrow(new RuntimeException("boom"));
        assertDoesNotThrow(() -> assertNull(service.synthesize("你好")));

        props.setMode("local");
        when(local.synthesize(any())).thenThrow(new IllegalStateException("conn refused"));
        assertDoesNotThrow(() -> assertNull(service.synthesize("你好")));
    }

    @Test
    @DisplayName("空文本 / null 文本 → 直接 null，不调用任何引擎")
    void blankText_skipsEngine() {
        props.setMode("cloud");
        assertNull(service.synthesize(""));
        assertNull(service.synthesize(null));
        assertNull(service.synthesize("   "));
        verifyNoInteractions(cloud, local, preset);
    }

    @Test
    @DisplayName("完整入口：显式参数与情绪透传给引擎")
    void synthesize_passesParams() {
        props.setMode("preset");
        when(preset.synthesize(any())).thenReturn("/tmp/d.mp3");

        TtsParam param = TtsParam.of("zh-CN-XiaoxiaoNeural", 1.1, 1.05);
        service.synthesize("哼，才不想你", param, "shy");

        ArgumentCaptor<TtsRequest> captor = ArgumentCaptor.forClass(TtsRequest.class);
        verify(preset).synthesize(captor.capture());
        TtsRequest req = captor.getValue();
        assertEquals("shy", req.emotion());
        assertEquals("zh-CN-XiaoxiaoNeural", req.voice());
        assertEquals(1.1, req.speed(), 1e-9);
        assertEquals(1.05, req.pitch(), 1e-9);
    }

    @Test
    @DisplayName("prepareText：去标签、竖线转逗号、感叹号叠加、语气词加波浪号")
    void prepareText_rules() {
        assertEquals("好啊，笨蛋", TtsService.prepareText("好啊|[happy]笨蛋"));
        assertEquals("真的吗？？", TtsService.prepareText("真的吗?"));
        // 注意：原 generateVoice 的替换顺序就是「哼，」→「哼~，」再「哼」→「哼~」，故结果为「哼~~，」
        assertEquals("哼~~，讨厌", TtsService.prepareText("哼，讨厌"));
        assertEquals("", TtsService.prepareText(null));
        assertEquals("", TtsService.prepareText("   "));
    }
}
