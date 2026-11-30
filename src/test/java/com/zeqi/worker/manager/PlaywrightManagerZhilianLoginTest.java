package com.zeqi.worker.manager;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PlaywrightManagerZhilianLoginTest {

    @Test
    void identifiesPassportAndLoginUrlsAsNotLoggedIn() {
        assertTrue(PlaywrightManager.isZhilianLoginUrl(null));
        assertTrue(PlaywrightManager.isZhilianLoginUrl(""));
        assertTrue(PlaywrightManager.isZhilianLoginUrl("about:blank"));
        assertTrue(PlaywrightManager.isZhilianLoginUrl("https://passport.zhaopin.com/login"));
        assertTrue(PlaywrightManager.isZhilianLoginUrl("https://passport.zhaopin.com/login?bkurl=https%3A%2F%2Fwww.zhaopin.com"));
        assertTrue(PlaywrightManager.isZhilianLoginUrl("https://www.zhaopin.com/login"));

        assertFalse(PlaywrightManager.isZhilianLoginUrl("https://www.zhaopin.com/"));
        assertFalse(PlaywrightManager.isZhilianLoginUrl("https://i.zhaopin.com/"));
    }

    @Test
    void doesNotTreatPassportQrCodePageAsLoggedInEvenWithoutHomeLoginButton() {
        PlaywrightManager pm = new PlaywrightManager();
        Page page = mock(Page.class);
        Locator emptyLocator = mock(Locator.class);
        when(emptyLocator.first()).thenReturn(emptyLocator);
        when(emptyLocator.count()).thenReturn(0);
        when(page.locator(anyString())).thenReturn(emptyLocator);
        when(page.url()).thenReturn("https://passport.zhaopin.com/login");

        pm.setZhilianPageForTest(page);

        assertFalse(pm.checkIfZhilianLoggedIn(), "passport 登录扫码页没有首页登录按钮，绝不能误判为已登录");
        assertFalse(pm.isLoggedIn("zhilian"));
    }

    @Test
    void doesNotTreatVisibleQrCodePanelOnZhilianDomainAsLoggedIn() {
        PlaywrightManager pm = new PlaywrightManager();
        Page page = mock(Page.class);
        Locator loginBtn = mock(Locator.class);
        when(loginBtn.first()).thenReturn(loginBtn);
        when(loginBtn.count()).thenReturn(0);

        Locator qrPanel = mock(Locator.class);
        when(qrPanel.first()).thenReturn(qrPanel);
        when(qrPanel.count()).thenReturn(1);
        when(qrPanel.isVisible(any(Locator.IsVisibleOptions.class))).thenReturn(true);

        when(page.url()).thenReturn("https://www.zhaopin.com/");
        when(page.locator("a.home-header__c-no-login")).thenReturn(loginBtn);
        when(page.locator("div.zppp-panel-normal-bar__img, div.passport-login, #J_loginWrap, div[class*='qrcode'], img[src*='qrcode']"))
                .thenReturn(qrPanel);

        pm.setZhilianPageForTest(page);

        assertFalse(pm.checkIfZhilianLoggedIn(), "页面存在可见扫码面板时不应判为已登录");
    }

    @Test
    void recognizesLoggedInUserCenterUrlAfterScan() {
        PlaywrightManager pm = new PlaywrightManager();
        Page page = mock(Page.class);
        Locator emptyLocator = mock(Locator.class);
        when(emptyLocator.first()).thenReturn(emptyLocator);
        when(emptyLocator.count()).thenReturn(0);
        when(page.locator(anyString())).thenReturn(emptyLocator);
        when(page.url()).thenReturn("https://i.zhaopin.com/");

        pm.setZhilianPageForTest(page);

        assertTrue(pm.checkIfZhilianLoggedIn(), "扫码跳转至 i.zhaopin.com 且无登录面板时应判为已登录");
    }
}
