import { ChangeDetectorRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router } from '@angular/router';
import { ReuseTabService } from '@delon/abc/reuse-tab';
import { ALAIN_I18N_TOKEN, SettingsService, _HttpClient } from '@delon/theme';
import { createWWLoginPanel, type WWLoginOptions } from '@wecom/jssdk';
import { NzMessageService } from 'ng-zorro-antd/message';
import { of, Subject } from 'rxjs';
import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest';

import { UserLoginComponent } from './login.component';
import { Message } from '../../../entity/Message';
import { SocialsProvider } from '../../../entity/SocialsProvider';
import { AuthnService } from '../../../service/authn.service';
import { ImageCaptchaService } from '../../../service/image-captcha.service';
import { QrCodeService } from '../../../service/qr-code.service';
import { SocialsProviderService } from '../../../service/socials-provider.service';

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
  const config = {
    clientId: 'synthetic-corp',
    agentId: 'synthetic-agent',
    redirectUri: 'https://sso.example.com/maxkey/passport/callback/workweixin',
    state: 'synthetic-server-state'
  };

  beforeEach(() => {
    vi.clearAllMocks();
    options = undefined;
    vi.stubGlobal('WwLogin', vi.fn());
    vi.mocked(createWWLoginPanel).mockImplementation(value => {
      options = value;
      return { el: document.createElement('iframe'), unmount };
    });
    TestBed.configureTestingModule({
      providers: [
        { provide: Router, useValue: router },
        { provide: ActivatedRoute, useValue: { snapshot: { queryParams: {} } } },
        { provide: SettingsService, useValue: {} },
        { provide: AuthnService, useValue: { clearUser: vi.fn() } },
        { provide: SocialsProviderService, useValue: { scanqrcode: vi.fn(() => of({ code: 0, data: config })) } },
        { provide: ImageCaptchaService, useValue: {} },
        { provide: QrCodeService, useValue: {} },
        { provide: ReuseTabService, useValue: null },
        { provide: NzMessageService, useValue: {} },
        { provide: _HttpClient, useValue: {} },
        { provide: ALAIN_I18N_TOKEN, useValue: { currentLang: 'zh-CN' } },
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
    vi.unstubAllGlobals();
  });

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
});
