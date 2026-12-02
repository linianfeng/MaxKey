import { ChangeDetectorRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router } from '@angular/router';
import { ReuseTabService } from '@delon/abc/reuse-tab';
import { ALAIN_I18N_TOKEN, SettingsService, _HttpClient } from '@delon/theme';
import { createWWLoginPanel, type WWLoginOptions } from '@wecom/jssdk';
import { NzMessageService } from 'ng-zorro-antd/message';
import { of, Subject, throwError } from 'rxjs';
import { beforeEach, afterEach, describe, expect, it, vi, type MockInstance } from 'vitest';

import { UserLoginComponent } from './login.component';
import { Message } from '../../../entity/Message';
import { SocialsProvider } from '../../../entity/SocialsProvider';
import { AuthnService } from '../../../service/authn.service';
import { ImageCaptchaService } from '../../../service/image-captcha.service';
import { QrCodeService } from '../../../service/qr-code.service';
import { SocialsProviderService } from '../../../service/socials-provider.service';
import { CONSTS } from '../../../shared/consts';

vi.mock('@wecom/jssdk', async importOriginal => ({
  ...(await importOriginal<typeof import('@wecom/jssdk')>()),
  createWWLoginPanel: vi.fn()
}));

/** 隔离腾讯网络，验证实际登录组件确实接入桌面状态检测和统一授权回调。 */
describe('UserLoginComponent 企业微信登录', () => {
  let component: UserLoginComponent;
  let options: WWLoginOptions | undefined;
  const unmount = vi.fn();
  const router = { navigate: vi.fn().mockResolvedValue(true) };
  const route = { snapshot: { queryParams: {} as Record<string, string | string[]> } };
  const authorize = vi.fn();
  const fanyi = vi.fn((key: string) => key);
  const originalUserAgent = window.navigator.userAgent;
  const authorizationUrl = 'https://open.weixin.qq.com/connect/oauth2/authorize?synthetic=1';
  const config = {
    clientId: 'synthetic-corp',
    agentId: 'synthetic-agent',
    redirectUri: 'https://sso.example.com/passport/callback/workweixin',
    state: 'synthetic-server-state'
  };

  beforeEach(() => {
    vi.clearAllMocks();
    authorize.mockReset().mockReturnValue(of({ code: 0, message: '', data: authorizationUrl }));
    options = undefined;
    Object.keys(route.snapshot.queryParams).forEach(key => delete route.snapshot.queryParams[key]);
    sessionStorage.clear();
    vi.stubGlobal('WwLogin', vi.fn());
    vi.mocked(createWWLoginPanel).mockImplementation(value => {
      options = value;
      return { el: document.createElement('iframe'), unmount };
    });
    TestBed.configureTestingModule({
      providers: [
        { provide: Router, useValue: router },
        { provide: ActivatedRoute, useValue: route },
        { provide: SettingsService, useValue: {} },
        { provide: AuthnService, useValue: { clearUser: vi.fn() } },
        {
          provide: SocialsProviderService,
          useValue: { authorize, scanqrcode: vi.fn(() => of({ code: 0, data: config })) }
        },
        { provide: ImageCaptchaService, useValue: {} },
        { provide: QrCodeService, useValue: {} },
        { provide: ReuseTabService, useValue: null },
        { provide: NzMessageService, useValue: {} },
        { provide: _HttpClient, useValue: {} },
        { provide: ALAIN_I18N_TOKEN, useValue: { currentLang: 'zh-CN', fanyi } },
        { provide: ChangeDetectorRef, useValue: { detectChanges: vi.fn() } }
      ]
    });
    component = TestBed.runInInjectionContext(() => new UserLoginComponent());
    component.loginType = 'qrscan';
    component.socials = { qrScan: 'workweixin', providers: [] };
    const host = document.createElement('div');
    host.id = 'div_qrcodelogin';
    document.body.appendChild(host);
  });

  afterEach(() => {
    component.ngOnDestroy();
    document.getElementById('div_qrcodelogin')?.remove();
    Object.defineProperty(window.navigator, 'userAgent', { configurable: true, value: originalUserAgent });
    vi.unstubAllGlobals();
  });

  /** 准备企业微信内置浏览器中的正常登录页。 */
  function prepareAutoLogin(): void {
    Object.defineProperty(window.navigator, 'userAgent', {
      configurable: true,
      value: 'Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 wxwork/4.1.20'
    });
    component.loginType = 'normal';
    component.socials = { qrScan: 'workweixin', providers: [] };
  }

  /** 拦截真实跳转，避免 jsdom 尝试加载外部授权地址。 */
  function spyOnAuthorizationRedirect(): MockInstance<(url: string) => void> {
    return vi
      .spyOn(component as unknown as { redirectToAuthorization(url: string): void }, 'redirectToAuthorization')
      .mockImplementation(() => undefined);
  }

  it('使用支持桌面登录状态检测的新版面板', async () => {
    await component.qrScanWorkweixin(config);
    expect(createWWLoginPanel).toHaveBeenCalledOnce();
    expect(options?.onCheckWeComLogin).toEqual(expect.any(Function));
    expect(options?.params.redirect_uri).toBe(config.redirectUri);
    expect(options?.params.state).toBe(config.state);
    expect(options?.params.redirect_type).toBe('callback');
    expect(options?.params.panel_size).toBe('small');
  });

  it('检测到桌面已登录时等待用户确认，不直接建立平台会话', async () => {
    await component.qrScanWorkweixin(config);
    options?.onCheckWeComLogin?.({ isWeComLogin: true });
    expect(component.wecomDesktopLoggedIn).toBe(true);
    expect(router.navigate).not.toHaveBeenCalled();
  });

  it('桌面未登录时保留官方扫码面板', async () => {
    await component.qrScanWorkweixin(config);
    options?.onCheckWeComLogin?.({ isWeComLogin: false });
    expect(component.wecomDesktopLoggedIn).toBe(false);
    expect(component.qrError).toBe(false);
    expect(router.navigate).not.toHaveBeenCalled();
  });

  it('确认成功后只提交一次授权码，并沿用服务端 state', async () => {
    await component.qrScanWorkweixin(config);
    options?.onLoginSuccess?.({ code: 'synthetic-auth-code' });
    options?.onLoginSuccess?.({ code: 'synthetic-duplicate-code' });
    expect(router.navigate).toHaveBeenCalledExactlyOnceWith(['/passport/callback/workweixin'], {
      queryParams: { code: 'synthetic-auth-code', state: config.state },
      replaceUrl: true
    });
  });

  it('切回账号面板时卸载检测，忽略迟到的授权结果', async () => {
    await component.qrScanWorkweixin(config);
    component.switchLoginType('normal');
    options?.onLoginSuccess?.({ code: 'synthetic-stale-code' });
    options?.onCheckWeComLogin?.({ isWeComLogin: true });
    expect(unmount).toHaveBeenCalledOnce();
    expect(router.navigate).not.toHaveBeenCalled();
    expect(component.loginType).toBe('normal');
  });

  it('切换后不再创建仍在加载的官方面板', async () => {
    const mounting = component.qrScanWorkweixin(config);
    component.switchLoginType('normal');
    await mounting;
    expect(createWWLoginPanel).not.toHaveBeenCalled();
  });

  it('切换后取消未完成的服务端配置请求', () => {
    const pending = new Subject<Message<SocialsProvider>>();
    const providers = TestBed.inject(SocialsProviderService);
    vi.mocked(providers.scanqrcode).mockReturnValue(pending);
    component.getScanQrCode();
    component.switchLoginType('normal');
    pending.next({ code: 0, message: '', data: config });
    expect(pending.observed).toBe(false);
    expect(createWWLoginPanel).not.toHaveBeenCalled();
  });

  it('授权配置失败时显示可重试状态，不伪造快速登录成功', () => {
    const providers = TestBed.inject(SocialsProviderService);
    vi.mocked(providers.scanqrcode).mockReturnValue(of({ code: 1, message: 'synthetic failure', data: null }));
    component.getScanQrCode();
    expect(component.qrError).toBe(true);
    expect(component.qrLoading).toBe(false);
    expect(createWWLoginPanel).not.toHaveBeenCalled();
    expect(router.navigate).not.toHaveBeenCalled();
  });

  it('企业微信内置浏览器默认自动授权并跳转一次', () => {
    prepareAutoLogin();
    const redirect = spyOnAuthorizationRedirect();

    component.tryAutoWecomLogin();
    component.tryAutoWecomLogin();

    expect(authorize).toHaveBeenCalledExactlyOnceWith('workweixin');
    expect(component.wecomAutoRedirecting).toBe(true);
    expect(redirect).toHaveBeenCalledExactlyOnceWith(authorizationUrl);
    expect(sessionStorage.getItem(CONSTS.WECOM_AUTO_SUPPRESSED)).toBe('1');
  });

  it('非企业微信内置浏览器不自动跳转', () => {
    prepareAutoLogin();
    Object.defineProperty(window.navigator, 'userAgent', {
      configurable: true,
      value: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/142.0.0.0 Safari/537.36'
    });
    const redirect = spyOnAuthorizationRedirect();

    component.tryAutoWecomLogin();

    expect(authorize).not.toHaveBeenCalled();
    expect(component.wecomAutoRedirecting).toBe(false);
    expect(redirect).not.toHaveBeenCalled();
  });

  it('企业微信扫码提供者未启用时不自动跳转', () => {
    prepareAutoLogin();
    component.socials = { qrScan: 'dingtalk', providers: [] };
    const redirect = spyOnAuthorizationRedirect();

    component.tryAutoWecomLogin();

    expect(authorize).not.toHaveBeenCalled();
    expect(component.wecomAutoRedirecting).toBe(false);
    expect(redirect).not.toHaveBeenCalled();
  });

  it.each(['0', 'false', 'off'])('wecom_auto=%s 禁止当前页面自动跳转', autoValue => {
    prepareAutoLogin();
    route.snapshot.queryParams[CONSTS.WECOM_AUTO] = autoValue;
    const redirect = spyOnAuthorizationRedirect();

    component.tryAutoWecomLogin();

    expect(authorize).not.toHaveBeenCalled();
    expect(component.wecomAutoRedirecting).toBe(false);
    expect(redirect).not.toHaveBeenCalled();
  });

  it('默认遵守当前标签页的抑制标记', () => {
    prepareAutoLogin();
    sessionStorage.setItem(CONSTS.WECOM_AUTO_SUPPRESSED, '1');
    const redirect = spyOnAuthorizationRedirect();

    component.tryAutoWecomLogin();

    expect(authorize).not.toHaveBeenCalled();
    expect(component.wecomAutoRedirecting).toBe(false);
    expect(redirect).not.toHaveBeenCalled();
  });

  it.each(['1', 'true', 'on'])('wecom_auto=%s 可显式覆盖当前标签页的抑制标记', autoValue => {
    prepareAutoLogin();
    sessionStorage.setItem(CONSTS.WECOM_AUTO_SUPPRESSED, '1');
    route.snapshot.queryParams[CONSTS.WECOM_AUTO] = autoValue;
    const redirect = spyOnAuthorizationRedirect();

    component.tryAutoWecomLogin();

    expect(authorize).toHaveBeenCalledExactlyOnceWith('workweixin');
    expect(redirect).toHaveBeenCalledExactlyOnceWith(authorizationUrl);
  });

  it('用户主动开始其他登录操作后不再自动跳转', () => {
    prepareAutoLogin();
    component.markManualLogin();
    const redirect = spyOnAuthorizationRedirect();

    component.tryAutoWecomLogin();

    expect(authorize).not.toHaveBeenCalled();
    expect(component.wecomAutoRedirecting).toBe(false);
    expect(redirect).not.toHaveBeenCalled();
  });

  it('切换登录方式时取消未完成的自动授权请求', () => {
    prepareAutoLogin();
    const pending = new Subject<Message<SocialsProvider>>();
    authorize.mockReturnValue(pending);
    const redirect = spyOnAuthorizationRedirect();
    vi.spyOn(component, 'getScanQrCode').mockImplementation(() => undefined);

    component.tryAutoWecomLogin();
    expect(component.wecomAutoRedirecting).toBe(true);

    component.switchLoginType('qrscan');

    expect(pending.observed).toBe(false);
    expect(component.wecomAutoRedirecting).toBe(false);
    expect(sessionStorage.getItem(CONSTS.WECOM_AUTO_SUPPRESSED)).toBe('1');
    pending.next({ code: 0, message: '', data: authorizationUrl });
    expect(redirect).not.toHaveBeenCalled();
  });

  it('自动授权请求失败时恢复表单并提示使用其他方式', () => {
    prepareAutoLogin();
    authorize.mockReturnValue(throwError(() => new Error('synthetic network failure')));
    const redirect = spyOnAuthorizationRedirect();

    component.tryAutoWecomLogin();

    expect(component.wecomAutoRedirecting).toBe(false);
    expect(component.error).toBe('voion.wecom.auto-failed');
    expect(fanyi).toHaveBeenCalledWith('voion.wecom.auto-failed');
    expect(redirect).not.toHaveBeenCalled();
    expect(sessionStorage.getItem(CONSTS.WECOM_AUTO_SUPPRESSED)).toBeNull();
  });

  it('自动授权接口返回业务失败时恢复表单', () => {
    prepareAutoLogin();
    authorize.mockReturnValue(of({ code: 1, message: 'synthetic failure', data: authorizationUrl }));
    const redirect = spyOnAuthorizationRedirect();

    component.tryAutoWecomLogin();

    expect(component.wecomAutoRedirecting).toBe(false);
    expect(component.error).toBe('voion.wecom.auto-failed');
    expect(redirect).not.toHaveBeenCalled();
    expect(sessionStorage.getItem(CONSTS.WECOM_AUTO_SUPPRESSED)).toBeNull();
  });

  it('授权地址无效时恢复表单且不建立抑制标记', () => {
    prepareAutoLogin();
    authorize.mockReturnValue(of({ code: 0, message: '', data: '' }));
    const redirect = spyOnAuthorizationRedirect();

    component.tryAutoWecomLogin();

    expect(component.wecomAutoRedirecting).toBe(false);
    expect(component.error).toBe('voion.wecom.auto-failed');
    expect(redirect).not.toHaveBeenCalled();
    expect(sessionStorage.getItem(CONSTS.WECOM_AUTO_SUPPRESSED)).toBeNull();
  });

  it('离开页面时取消未完成的自动授权请求', () => {
    prepareAutoLogin();
    const pending = new Subject<Message<SocialsProvider>>();
    authorize.mockReturnValue(pending);
    const redirect = spyOnAuthorizationRedirect();

    component.tryAutoWecomLogin();
    component.ngOnDestroy();

    expect(pending.observed).toBe(false);
    pending.next({ code: 0, message: '', data: authorizationUrl });
    expect(redirect).not.toHaveBeenCalled();
  });
});
