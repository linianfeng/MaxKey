/*
 * Copyright [2022] [MaxKey of copyright http://www.maxkey.top]
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { NgTemplateOutlet } from '@angular/common';
import { ChangeDetectionStrategy, ChangeDetectorRef, Component, OnInit, OnDestroy, inject } from '@angular/core';
import { AbstractControl, FormBuilder, FormGroup, Validators } from '@angular/forms';
import { Router, ActivatedRoute } from '@angular/router';
import { ReuseTabService } from '@delon/abc/reuse-tab';
import { ALAIN_I18N_TOKEN, SettingsService, _HttpClient } from '@delon/theme';
import type { WWLoginInstance } from '@wecom/jssdk';
import { NzSafeAny } from 'ng-zorro-antd/core/types';
import { NzMessageService } from 'ng-zorro-antd/message';
import { Subscription } from 'rxjs';
import { finalize } from 'rxjs/operators';

import { AuthnService } from '../../../service/authn.service';
import { ImageCaptchaService } from '../../../service/image-captcha.service';
import { QrCodeService } from '../../../service/qr-code.service';
import { SocialsProviderService } from '../../../service/socials-provider.service';
import { CONSTS } from '../../../shared/consts';
import { SHARED_IMPORTS } from '../../../shared/shared-imports';

/** 服务端生成的企业微信授权配置，state 必须继续由现有 OAuth 回调核验。 */
interface WecomLoginConfig {
  /** 企业标识。 */
  clientId: string;
  /** 自建应用标识。 */
  agentId: string;
  /** 同域登录回调地址，传入 SDK 时不重复编码。 */
  redirectUri: string;
  /** 服务端生成并缓存的本次授权状态值。 */
  state: string;
}

/** 集团账号登录入口，沿用 MaxKey 的验证码、扫码及多因素认证流程。 */
@Component({
  selector: 'passport-login',
  templateUrl: './login.component.html',
  imports: [NgTemplateOutlet, ...SHARED_IMPORTS],
  styleUrls: ['./login.component.less'],
  changeDetection: ChangeDetectionStrategy.OnPush
})
export class UserLoginComponent implements OnInit, OnDestroy {
  private readonly fb = inject(FormBuilder);
  private readonly router = inject(Router);
  private readonly settingsService = inject(SettingsService);
  private readonly authnService = inject(AuthnService);
  private readonly socialsProviderService = inject(SocialsProviderService);
  private readonly imageCaptchaService = inject(ImageCaptchaService);
  private readonly qrCodeService = inject(QrCodeService);
  private readonly reuseTabService = inject(ReuseTabService, { optional: true });
  private readonly route = inject(ActivatedRoute);
  private readonly msg = inject(NzMessageService);
  private readonly cdr = inject(ChangeDetectorRef);
  private readonly http = inject(_HttpClient);
  private readonly i18n = inject(ALAIN_I18N_TOKEN);

  private wecomLoginPanel?: WWLoginInstance;
  private autoLoginRequest?: Subscription;
  private autoLoginChecked = false;
  private manualLoginRequested = false;
  private qrRequest?: Subscription;
  private qrPollInterval?: ReturnType<typeof setInterval>;
  private qrSessionGeneration = 0;
  private destroyed = false;

  /** 自动跳转企业微信期间显示状态，并阻止表单继续接收操作。 */
  wecomAutoRedirecting = false;
  /** 面板及桌面状态检测正在初始化时显示占位提示。 */
  qrLoading = false;
  /** 授权配置、SDK 加载或登录失败时保留等高重试区域。 */
  qrError = false;
  /** 官方组件返回的桌面登录状态；null 表示尚未完成检测。 */
  wecomDesktopLoggedIn: boolean | null = null;

  socials: {
    providers: NzSafeAny[];
    qrScan: string;
  } = {
    providers: [],
    qrScan: ''
  };

  form: FormGroup = this.fb.group({
    userName: [null, [Validators.required]],
    password: [null, [Validators.required]],
    captcha: [null, [Validators.required]],
    mobile: [null, [Validators.required, Validators.pattern(/^1\d{10}$/)]],
    otpCaptcha: [null, [Validators.required]],
    remember: [false]
  });
  error = '';
  switchTab = true;
  loginType = 'normal';
  loading = false;
  passwordVisible = false;
  qrexpire = false;
  passkeyEnabled = false;
  passkeyAllowedOrigins = [];
  imageCaptcha = '';
  captchaType = '';
  state = '';
  count = 0;
  interval$: any;
  //二维码内容
  ticket = '';

  ngOnInit(): void {
    //set redirect_uri , is BASE64URL
    if (this.route.snapshot.queryParams[CONSTS.REDIRECT_URI]) {
      this.authnService.setRedirectUri(this.route.snapshot.queryParams[CONSTS.REDIRECT_URI]);
    }

    // congress 入口由外部系统直接换取会话，不能同时触发企微自动跳转。
    const congress = this.route.snapshot.queryParams[CONSTS.CONGRESS];
    if (congress) {
      this.markManualLogin();
      this.congressLogin(congress);
    }

    //init socials,state
    this.authnService.clear();

    this.get();

    this.cdr.detectChanges();
  }

  get() {
    this.authnService
      .get({ remember_me: localStorage.getItem(CONSTS.REMEMBER) })
      .pipe(
        finalize(() => {
          this.loading = false;
          this.cdr.detectChanges();
        })
      )
      .subscribe(res => {
        this.loading = true;
        if (res.code !== 0) {
          this.error = res.msg;
        } else {
          // 清空路由复用信息
          //console.log(res.data);
          //REMEMBER ME
          if (res.data.token) {
            // 清空路由复用信息
            //this.reuseTabService?.clear();
            // 设置用户Token信息
            this.authnService.auth(res.data);
            this.authnService.navigate({});
          } else {
            this.socials = res.data.socials;
            this.state = res.data.state;
            this.captchaType = res.data.captcha;
            this.passkeyEnabled = res.data.passkeyEnabled;
            this.passkeyAllowedOrigins = res.data.passkeyAllowedOrigins;
            let passkeyAllowedOriginsMatch = false;
            for (let allowedOrigin of this.passkeyAllowedOrigins) {
              console.log(`passkey allowedOrigin ${allowedOrigin}`);
              console.log(`location ${window.location.href}`);
              if (
                window.location.href.startsWith('http://localhost') ||
                (window.location.href.startsWith('https') && window.location.href.indexOf(allowedOrigin) > -1)
              ) {
                console.log(window.location.href.indexOf(allowedOrigin) > -1);
                passkeyAllowedOriginsMatch = true;
              }
            }
            if (window.PublicKeyCredential && this.passkeyEnabled && passkeyAllowedOriginsMatch) {
              this.passkeyEnabled = true;
            } else {
              this.passkeyEnabled = false;
            }
            if (this.captchaType === 'NONE') {
              //清除校验规则
              this.form.get('captcha')?.clearValidators();
            } else {
              //init image captcha
              this.getImageCaptcha();
            }
            this.tryAutoWecomLogin();
          }
        }
      });
  }

  congressLogin(congress: string) {
    this.authnService
      .congress({
        congress: congress
      })
      .pipe(
        finalize(() => {
          this.loading = false;
          this.cdr.detectChanges();
        })
      )
      .subscribe(res => {
        this.loading = true;
        if (res.code !== 0) {
          this.error = res.msg;
        } else {
          // 清空路由复用信息
          //this.reuseTabService.clear();
          // 设置用户Token信息
          this.authnService.auth(res.data);
          this.authnService.navigate({});
        }
      });
  }

  /** 切换密码可见性，供可键盘操作的显隐按钮调用。 */
  togglePasswordVisibility(): void {
    this.passwordVisible = !this.passwordVisible;
  }

  /**
   * 切换登录面板并释放旧授权，避免迟到的二维码响应覆盖当前登录方式。
   *
   * @param type 用户选中的登录方式。
   */
  switchLoginType(type: 'normal' | 'qrscan'): void {
    this.markManualLogin();
    if (this.loginType === type) return;
    this.disposeQrLogin();
    this.loginType = type;
    this.error = '';
    this.cdr.detectChanges();
    if (type === 'qrscan') this.getScanQrCode();
  }

  /**
   * 按页签的标准方向键规则切换，键盘焦点移动时不滚动页面。
   *
   * @param event 页签上的键盘事件。
   */
  onLoginTabKeydown(event: KeyboardEvent): void {
    if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
    event.preventDefault();
    const type = event.key === 'Home' ? 'normal' : event.key === 'End' ? 'qrscan' : this.loginType === 'normal' ? 'qrscan' : 'normal';
    this.switchLoginType(type);
    document.getElementById(`login-tab-${type}`)?.focus({ preventScroll: true });
  }

  // #region fields

  get userName(): AbstractControl {
    return this.form.get('userName')!;
  }

  get password(): AbstractControl {
    return this.form.get('password')!;
  }

  get mobile(): AbstractControl {
    return this.form.get('mobile')!;
  }

  get captcha(): AbstractControl {
    return this.form.get('captcha')!;
  }

  get otpCaptcha(): AbstractControl {
    return this.form.get('otpCaptcha')!;
  }

  get remember(): AbstractControl {
    return this.form.get('remember')!;
  }

  // #endregion

  // #region get captcha
  getImageCaptcha(): void {
    this.imageCaptchaService.captcha({ state: this.state, captcha: this.captchaType }).subscribe(res => {
      if (res.code == 0) {
        this.imageCaptcha = res.data.image;
        this.cdr.detectChanges();
      } else {
        //令牌失效时，重新刷新页面
        window.location.reload();
      }
    });
  }

  //send sms
  sendOtpCode(): void {
    this.markManualLogin();
    if (this.mobile.invalid) {
      this.mobile.markAsDirty({ onlySelf: true });
      this.mobile.updateValueAndValidity({ onlySelf: true });
      return;
    }
    this.authnService.produceOtp({ mobile: this.mobile.value }).subscribe(res => {
      if (res.code !== 0) {
        this.msg.success(`发送失败`);
      }
    });
    this.count = 59;
    this.interval$ = setInterval(() => {
      this.count -= 1;
      if (this.count <= 0) {
        clearInterval(this.interval$);
      }
      this.cdr.detectChanges();
    }, 1000);
  }

  // #endregion

  /** 只在账号或手机面板提交密码认证，企业微信面板由官方组件完成授权。 */
  submit(): void {
    if (this.loginType === 'qrscan') return;
    this.markManualLogin();
    this.error = '';
    if (this.loginType === 'normal') {
      this.userName.markAsDirty();
      this.userName.updateValueAndValidity();
      this.password.markAsDirty();
      this.password.updateValueAndValidity();
      this.captcha.markAsDirty();
      this.captcha.updateValueAndValidity();
      if (this.userName.invalid || this.password.invalid || this.captcha.invalid) {
        return;
      }
    } else {
      this.mobile.markAsDirty();
      this.mobile.updateValueAndValidity();
      this.otpCaptcha.markAsDirty();
      this.otpCaptcha.updateValueAndValidity();
      if (this.mobile.invalid || this.otpCaptcha.invalid) {
        return;
      }
    }

    localStorage.setItem(CONSTS.REMEMBER, this.form.get(CONSTS.REMEMBER)?.value);

    this.loading = true;
    this.cdr.detectChanges();
    this.authnService
      .login({
        authType: this.loginType,
        state: this.state,
        username: this.userName.value,
        password: this.password.value,
        captcha: this.captcha.value,
        mobile: this.mobile.value,
        otpCaptcha: this.otpCaptcha.value,
        remeberMe: this.remember.value
      })
      .pipe(
        finalize(() => {
          this.cdr.detectChanges();
        })
      )
      .subscribe(res => {
        if (res.code !== 0) {
          this.loading = false;
          this.error = res.message;
          //this.msg.error(this.error);
          if (this.loginType === 'normal') {
            this.getImageCaptcha();
          }
        } else {
          // 清空路由复用信息
          //this.reuseTabService.clear();
          if (res.data.twoFactor === '0') {
            // 设置用户Token信息
            this.authnService.auth(res.data);
            this.authnService.navigate({});
          } else {
            localStorage.setItem(CONSTS.TWO_FACTOR_DATA, JSON.stringify(res.data));
            this.router.navigateByUrl('/passport/tfa');
          }
        }
        this.cdr.detectChanges();
      });
  }

  // #region social
  /** 企业微信桌面浏览器入口统一进入快速登录面板，客户端内保留原网页授权。 */
  socialauth(provider: string): void {
    this.markManualLogin();
    if (provider === 'workweixin' && this.socials.qrScan === 'workweixin' && !this.isWecomClient()) {
      this.switchLoginType('qrscan');
      return;
    }
    this.authnService.clearUser();
    this.socialsProviderService.authorize(provider).subscribe(res => {
      //console.log(res.data);
      window.location.href = res.data;
    });
  }

  /** 获取服务端本次授权配置，只有当前面板可以接收异步结果。 */
  getScanQrCode(): void {
    this.disposeQrLogin();
    const generation = this.qrSessionGeneration;
    this.qrexpire = false;
    this.qrLoading = true;
    this.qrError = false;
    this.wecomDesktopLoggedIn = null;
    this.authnService.clearUser();
    if (this.socials.qrScan === 'workweixin' && this.isWecomClient()) {
      this.socialauth('workweixin');
      return;
    }
    if (this.socials.qrScan === 'workweixin' || this.socials.qrScan === 'dingtalk' || this.socials.qrScan === 'feishu') {
      this.qrRequest = this.socialsProviderService.scanqrcode(this.socials.qrScan).subscribe({
        next: res => {
          if (!this.isCurrentQrSession(generation)) return;
          if (res.code === 0) {
            if (this.socials.qrScan === 'workweixin') {
              void this.qrScanWorkweixin(res.data, generation);
            } else if (this.socials.qrScan === 'dingtalk') {
              this.qrScanDingtalk(res.data);
              this.qrLoading = false;
            } else if (this.socials.qrScan === 'feishu') {
              this.qrScanFeishu(res.data);
              this.qrLoading = false;
            }
          } else {
            this.failQrLogin(generation);
          }
          this.cdr.detectChanges();
        },
        error: () => this.failQrLogin(generation)
      });
    } else {
      this.qrexpire = false;
      if (this.interval$) {
        clearInterval(this.interval$);
      }
      this.qrRequest = this.qrCodeService.getLoginQrCode().subscribe({
        next: res => {
          if (!this.isCurrentQrSession(generation)) return;
          if (res.code === 0 && res.data.rqCode) {
            // 使用返回的 rqCode
            const qrImageElement = document.getElementById('div_qrcodelogin');
            this.ticket = res.data.ticket;
            if (qrImageElement) {
              qrImageElement.innerHTML = `<img src="${res.data.rqCode}" alt="QR Code" style="width: 200px; height: 200px;">`;
            }

            /*   // 设置5分钟后 qrexpire 为 false
        setTimeout(() => {
          this.qrexpire = true;
          this.cdr.detectChanges(); // 更新视图
        }, 5 * 60 * 1000); // 5 分钟*/
            this.qrLoading = false;
            this.scanQrCodeLogin();
            this.cdr.detectChanges();
          } else {
            this.failQrLogin(generation);
          }
        },
        error: () => this.failQrLogin(generation)
      });
    }
  }

  /**
   * 二维码轮询登录
   */
  scanQrCodeLogin(): void {
    const generation = this.qrSessionGeneration;
    this.qrPollInterval = setInterval(() => {
      this.qrCodeService
        .loginByQrCode({
          authType: 'scancode',
          code: this.ticket,
          state: this.state
        })
        .subscribe(res => {
          if (!this.isCurrentQrSession(generation)) return;
          if (res.code === 0) {
            this.qrexpire = true;
            // 清空路由复用信息
            //this.reuseTabService.clear();
            // 设置用户Token信息
            this.authnService.auth(res.data);
            this.authnService.navigate({});
          } else if (res.code === 20004) {
            this.qrexpire = true;
          } else if (res.code === 20005) {
            this.get();
          }

          // Handle response here

          // If you need to stop the interval after a certain condition is met,
          // you can clear the interval like this:
          if (this.qrexpire) {
            clearInterval(this.qrPollInterval);
          }

          this.cdr.detectChanges(); // 更新视图
        });
    }, 5 * 1000); // 5 seconds
  }

  // #endregion

  /** 离开页面时卸载官方面板并取消请求、桌面检测及二维码轮询。 */
  ngOnDestroy(): void {
    this.destroyed = true;
    this.autoLoginRequest?.unsubscribe();
    this.autoLoginRequest = undefined;
    this.disposeQrLogin();
    if (this.interval$) {
      clearInterval(this.interval$);
    }
  }

  // #region QR Scan for workweixin, dingtalk ,feishu
  /**
   * 页面配置加载后尝试自动进入企业微信授权。
   *
   * 只允许当前标签页首次正常登录时执行一次；用户主动操作、退出后的抑制标记、
   * 非企微浏览器或未启用企业微信二维码提供者都会阻止跳转。
   */
  tryAutoWecomLogin(): void {
    if (this.autoLoginChecked) return;
    this.autoLoginChecked = true;
    if (!this.shouldAutoLoginWecom()) return;

    this.wecomAutoRedirecting = true;
    this.error = '';
    this.cdr.detectChanges();
    this.authnService.clearUser();
    this.autoLoginRequest = this.socialsProviderService.authorize('workweixin').subscribe({
      next: res => {
        this.autoLoginRequest = undefined;
        if (!this.wecomAutoRedirecting || this.destroyed) return;
        const authorizationUrl = res?.data;
        if (res?.code !== 0 || typeof authorizationUrl !== 'string' || authorizationUrl.length === 0) {
          this.failWecomAutoLogin();
          return;
        }
        // 先标记再离开页面，授权失败返回或浏览器后退时不能立即再次进入授权。
        sessionStorage.setItem(CONSTS.WECOM_AUTO_SUPPRESSED, '1');
        try {
          this.redirectToAuthorization(authorizationUrl);
        } catch {
          this.failWecomAutoLogin();
        }
      },
      error: () => {
        this.autoLoginRequest = undefined;
        this.failWecomAutoLogin();
      }
    });
  }

  /** 用户取消自动跳转，恢复账号密码表单，并抑制当前标签页再次自动进入。 */
  cancelWecomAutoLogin(): void {
    if (!this.wecomAutoRedirecting) return;
    sessionStorage.setItem(CONSTS.WECOM_AUTO_SUPPRESSED, '1');
    this.autoLoginRequest?.unsubscribe();
    this.autoLoginRequest = undefined;
    this.wecomAutoRedirecting = false;
    this.error = '';
    this.cdr.detectChanges();
  }

  /** 用户已选择其他登录方式或开始操作表单时，取消本次自动跳转。 */
  markManualLogin(): void {
    this.manualLoginRequested = true;
    if (this.wecomAutoRedirecting) {
      this.cancelWecomAutoLogin();
    }
  }

  /**
   * 创建官方新版登录面板：已登录桌面企业微信时显示确认面板，否则保留扫码。
   *
   * @param data 服务端生成的企业、应用、同域回调地址及授权状态。
   * @param generation 当前授权代次，用于拒绝切换面板后到达的旧回调。
   */
  async qrScanWorkweixin(data: WecomLoginConfig, generation = this.qrSessionGeneration): Promise<void> {
    try {
      const ww = await import('@wecom/jssdk');
      if (!this.isCurrentQrSession(generation)) return;
      const host = document.getElementById('div_qrcodelogin');
      if (!host || !data.clientId || !data.agentId || !data.redirectUri || !data.state) {
        this.failQrLogin(generation);
        return;
      }
      this.wecomLoginPanel?.unmount();
      host.replaceChildren();
      this.wecomLoginPanel = ww.createWWLoginPanel({
        el: host,
        params: {
          login_type: ww.WWLoginType.corpApp,
          appid: data.clientId,
          agentid: data.agentId,
          // 新 SDK 接受未编码地址，避免重复编码破坏已登记的同域回调。
          redirect_uri: data.redirectUri,
          state: data.state,
          redirect_type: ww.WWLoginRedirectType.callback,
          panel_size: ww.WWLoginPanelSizeType.small,
          lang: this.i18n.currentLang.startsWith('en') ? ww.WWLoginLangType.en : ww.WWLoginLangType.zh
        },
        onCheckWeComLogin: ({ isWeComLogin }) => {
          if (!this.isCurrentQrSession(generation)) return;
          this.wecomDesktopLoggedIn = isWeComLogin;
          this.cdr.detectChanges();
        },
        onLoginSuccess: ({ code }) => {
          if (!this.isCurrentQrSession(generation)) return;
          if (!code) {
            this.failQrLogin(generation);
            return;
          }
          // 桌面确认只是取得授权码；后端仍验证 state、企业身份及 ERP 账号状态。
          this.qrSessionGeneration++;
          void this.router.navigate(['/passport/callback/workweixin'], {
            queryParams: { code, state: data.state },
            replaceUrl: true
          });
        },
        onLoginFail: () => this.failQrLogin(generation)
      });
      this.wecomLoginPanel.el.title = this.i18n.currentLang.startsWith('en') ? 'WeCom sign-in' : '企业微信登录';
      this.qrLoading = false;
      this.cdr.detectChanges();
    } catch {
      this.failQrLogin(generation);
    }
  }

  /** 企业微信内置浏览器使用网页授权；系统浏览器使用支持桌面检测的官方面板。 */
  private isWecomClient(): boolean {
    return /wxwork|wecom/i.test(navigator.userAgent);
  }

  /** 判断本次页面加载是否允许自动进入企业微信授权。 */
  private shouldAutoLoginWecom(): boolean {
    if (this.destroyed || this.manualLoginRequested || this.loginType !== 'normal') return false;

    const autoValue = this.route.snapshot.queryParams[CONSTS.WECOM_AUTO];
    const preference = `${Array.isArray(autoValue) ? autoValue[0] : (autoValue ?? '')}`.toLowerCase();
    if (['0', 'false', 'off'].includes(preference)) return false;

    if (!this.isWecomClient() || this.socials?.qrScan?.toLowerCase() !== 'workweixin') return false;
    if (['1', 'true', 'on'].includes(preference)) return true;
    return sessionStorage.getItem(CONSTS.WECOM_AUTO_SUPPRESSED) !== '1';
  }

  /** 独立封装外部跳转，便于单元测试阻止真实页面导航。 */
  private redirectToAuthorization(url: string): void {
    window.location.replace(url);
  }

  /** 授权地址获取失败时恢复表单，保留手动企业微信入口。 */
  private failWecomAutoLogin(): void {
    this.autoLoginRequest = undefined;
    this.wecomAutoRedirecting = false;
    this.error = this.i18n.fanyi('voion.wecom.auto-failed');
    this.cdr.detectChanges();
  }

  /** 旧请求、重复授权回调及销毁后的组件都不能继续建立会话。 */
  private isCurrentQrSession(generation: number): boolean {
    return !this.destroyed && this.loginType === 'qrscan' && generation === this.qrSessionGeneration;
  }

  /** 只在当前授权失败时显示重试，保留面板占位以免错误提示引起跳动。 */
  private failQrLogin(generation: number): void {
    if (!this.isCurrentQrSession(generation)) return;
    this.qrLoading = false;
    this.qrError = true;
    this.cdr.detectChanges();
  }

  /** 主动取消旧授权及桌面检测监听，防止重复切换后残留 iframe 和后台登录。 */
  private disposeQrLogin(): void {
    this.qrSessionGeneration++;
    this.qrRequest?.unsubscribe();
    this.qrRequest = undefined;
    this.wecomLoginPanel?.unmount();
    this.wecomLoginPanel = undefined;
    if (this.qrPollInterval) clearInterval(this.qrPollInterval);
    this.qrPollInterval = undefined;
    this.qrLoading = false;
  }

  qrScanFeishu(data: any) {
    //see doc https://open.feishu.cn/document/common-capabilities/sso/web-application-sso/qr-sdk-documentation
    //remove old div
    let qrcodeDiv = document.querySelector('#div_qrcodelogin');
    qrcodeDiv?.childNodes.forEach(function (value, index, array) {
      qrcodeDiv?.removeChild(value);
    });
    // @ts-ignore
    fsredirectUri = `https://passport.feishu.cn/suite/passport/oauth/authorize?client_id=${data.clientId}&redirect_uri=${encodeURIComponent(
      data.redirectUri
    )}&response_type=code&state=${data.state}`;
    // @ts-ignore
    let redirectUri = fsredirectUri;
    // @ts-ignore
    QRLoginObj = QRLogin({
      id: 'div_qrcodelogin',
      goto: redirectUri,
      width: '300',
      height: '300',
      style: 'border: 0;'
    });
  }

  qrScanDingtalk(data: any) {
    //see doc https://open.dingtalk.com/document/isvapp-server/scan-qr-code-to-log-on-to-third-party-websites
    let url = encodeURIComponent(data.redirectUri);
    let gotodingtalk = encodeURIComponent(
      `https://oapi.dingtalk.com/connect/oauth2/sns_authorize?appid=${data.clientId}&response_type=code&scope=snsapi_login&state=${data.state}&redirect_uri=${url}`
    );
    // @ts-ignore
    ddredirect_uri = `https://oapi.dingtalk.com/connect/oauth2/sns_authorize?appid=${data.clientId}&response_type=code&scope=snsapi_login&state=${data.state}&redirect_uri=${data.redirectUri}`;
    // @ts-ignore
    let obj = DDLogin({
      id: 'div_qrcodelogin', //这里需要你在自己的页面定义一个HTML标签并设置id，例如<div id="login_container"></div>或<span id="login_container"></span>
      goto: gotodingtalk, //请参考注释里的方式
      style: 'border:none;background-color:#FFFFFF;',
      width: '360',
      height: '400'
    });
  }

  // #region QR Scan end

  qrScanMaxkey(data: any) {
    // @ts-ignore
    document.getElementById('div_qrcodelogin').innerHTML = '';
    // @ts-ignore
    let qrcode = new QRCode('div_qrcodelogin', {
      width: 200,
      height: 200,
      colorDark: '#000000',
      colorLight: '#ffffff'
    }).makeCode(data.state);
    //3分钟监听二维码
    this.count = 90;
    this.interval$ = setInterval(() => {
      this.count -= 1;
      if (this.loginType != 'qrscan') {
        clearInterval(this.interval$);
      }
      if (this.count <= 0) {
        clearInterval(this.interval$);
      }
      //轮询发送监听请求
      this.socialsProviderService.qrcallback(this.socials.qrScan, data.state).subscribe(res => {
        if (res.code === 0) {
          // 清空路由复用信息
          //this.reuseTabService.clear();
          // 设置用户Token信息
          this.authnService.auth(res.data);
          this.authnService.navigate({});
          clearInterval(this.interval$);
        } else if (res.code === 102) {
          // 二维码过期
          clearInterval(this.interval$);
          this.qrexpire = true;
          this.cdr.detectChanges();
        } else if (res.code === 103) {
          // 暂无用户扫码
        }
      });
      this.cdr.detectChanges();
    }, 2000);
  }

  /**
   * Passkey 无用户名登录
   */
  async passkeyLogin(): Promise<void> {
    this.markManualLogin();
    console.log('=== PASSKEY LOGIN DEBUG START ===');
    console.log('Passkey usernameless login clicked at:', new Date().toISOString());

    try {
      // 检查浏览器是否支持 WebAuthn
      if (!window.PublicKeyCredential) {
        console.error('WebAuthn not supported');
        this.msg.error('您的浏览器不支持 WebAuthn/Passkey 功能');
        return;
      }
      console.log('WebAuthn support confirmed');

      this.loading = true;
      this.cdr.detectChanges();

      // 1. 调用后端 API 获取认证选项（不传递任何用户信息）
      console.log('Step 1: Requesting authentication options from backend...');
      let authOptionsResponse;
      try {
        authOptionsResponse = await this.http.post<any>('/passkey/authentication/begin?_allow_anonymous=true', {}).toPromise();
      } catch (httpError: any) {
        console.error('HTTP error occurred:', httpError);
        // 处理HTTP错误，提取错误信息
        let errorMessage = '获取认证选项失败';
        if (httpError.error && httpError.error.message) {
          errorMessage = httpError.error.message;
        } else if (httpError.message) {
          errorMessage = httpError.message;
        }

        // 检查是否是没有注册 Passkey 的错误
        if (
          errorMessage.includes('没有注册任何 Passkey') ||
          errorMessage.includes('No Passkeys registered') ||
          errorMessage.includes('还没有注册任何 Passkey') ||
          errorMessage.includes('系统中还没有注册任何 Passkey')
        ) {
          // 直接显示友好提示并返回，不抛出错误避免被全局拦截器捕获
          this.msg.warning('还未注册 Passkey，请注册 Passkey');
          console.log('=== PASSKEY LOGIN DEBUG END ===');
          return;
        }
        throw new Error(errorMessage);
      }

      console.log('Backend auth options response:', authOptionsResponse);

      if (!authOptionsResponse || authOptionsResponse.code !== 0) {
        console.error('Failed to get auth options:', authOptionsResponse);
        // 检查是否是没有注册 Passkey 的错误
        const errorMessage = authOptionsResponse?.message || '获取认证选项失败';
        if (
          errorMessage.includes('没有注册任何 Passkey') ||
          errorMessage.includes('No Passkeys registered') ||
          errorMessage.includes('还没有注册任何 Passkey') ||
          errorMessage.includes('系统中还没有注册任何 Passkey')
        ) {
          // 直接显示友好提示并返回，不抛出错误避免被全局拦截器捕获
          this.msg.warning('还未注册 Passkey，请注册 Passkey');
          console.log('=== PASSKEY LOGIN DEBUG END ===');
          return;
        }
        throw new Error(errorMessage);
      }

      const authOptions = authOptionsResponse.data;
      console.log('Auth options received:', authOptions);

      // 检查返回的数据是否有效
      if (!authOptions || !authOptions.challenge) {
        console.error('Invalid auth options:', authOptions);
        throw new Error('服务器返回的认证选项无效');
      }

      // 2. 转换认证选项格式
      console.log('Step 2: Converting authentication options...');
      const convertedOptions: PublicKeyCredentialRequestOptions = {
        challenge: this.base64ToArrayBuffer(authOptions.challenge),
        timeout: authOptions.timeout || 60000,
        rpId: authOptions.rpId,
        userVerification: authOptions.userVerification || 'preferred'
        // 注意：不设置 allowCredentials，让认证器自动选择可用的凭据
      };
      console.log('Converted options:', {
        challengeLength: convertedOptions.challenge.byteLength,
        timeout: convertedOptions.timeout,
        rpId: convertedOptions.rpId,
        userVerification: convertedOptions.userVerification,
        allowCredentials: convertedOptions.allowCredentials || 'undefined (auto-select)'
      });

      // 3. 调用 WebAuthn API 进行认证
      console.log('Step 3: Calling WebAuthn API navigator.credentials.get()...');
      console.log('Available authenticators will be queried automatically');

      const credential = (await navigator.credentials.get({
        publicKey: convertedOptions
      })) as PublicKeyCredential;

      if (!credential) {
        console.error('No credential returned from WebAuthn API');
        throw new Error('认证失败');
      }

      console.log('=== CREDENTIAL DEBUG INFO ===');
      console.log('Credential ID:', credential.id);
      console.log('Credential ID length:', credential.id.length);
      console.log('Credential type:', credential.type);
      console.log('Credential rawId length:', credential.rawId.byteLength);
      console.log('Credential rawId as base64:', this.arrayBufferToBase64(credential.rawId));

      // 验证 credential.id 和 rawId 的一致性
      const rawIdBase64 = this.arrayBufferToBase64(credential.rawId);
      console.log('ID consistency check:');
      console.log('  credential.id:', credential.id);
      console.log('  rawId as base64:', rawIdBase64);
      console.log('  IDs match:', credential.id === rawIdBase64);

      const credentialResponse = credential.response as AuthenticatorAssertionResponse;
      console.log('Authenticator response type:', credentialResponse.constructor.name);
      console.log('User handle:', credentialResponse.userHandle ? this.arrayBufferToBase64(credentialResponse.userHandle) : 'null');
      console.log('=== END CREDENTIAL DEBUG INFO ===');

      // 4. 将认证结果发送到后端验证
      console.log('Step 4: Sending credential to backend for verification...');
      const requestPayload = {
        challengeId: authOptions.challengeId,
        credentialId: credential.id,
        authenticatorData: this.arrayBufferToBase64(credentialResponse.authenticatorData),
        clientDataJSON: this.arrayBufferToBase64(credentialResponse.clientDataJSON),
        signature: this.arrayBufferToBase64(credentialResponse.signature),
        userHandle: credentialResponse.userHandle ? this.arrayBufferToBase64(credentialResponse.userHandle) : null
      };
      console.log('Request payload to backend:', {
        challengeId: requestPayload.challengeId,
        credentialId: requestPayload.credentialId,
        credentialIdLength: requestPayload.credentialId.length,
        authenticatorDataLength: requestPayload.authenticatorData.length,
        clientDataJSONLength: requestPayload.clientDataJSON.length,
        signatureLength: requestPayload.signature.length,
        userHandle: requestPayload.userHandle
      });

      const finishResponse = await this.http.post<any>('/passkey/authentication/finish?_allow_anonymous=true', requestPayload).toPromise();
      console.log('Backend finish response:', finishResponse);

      if (!finishResponse || finishResponse.code !== 0) {
        console.error('Backend verification failed:', finishResponse);
        throw new Error(finishResponse?.message || 'Passkey认证失败');
      }

      // 5. 认证成功，设置用户信息并跳转
      console.log('Step 5: Authentication successful, setting user info...');
      const authResult = finishResponse.data;
      console.log('Auth result received:', authResult);

      this.msg.success(`Passkey 登录成功！欢迎 ${authResult.username || '用户'}`);

      // 清空路由复用信息
      console.log('Clearing reuse tab service...');
      //this.reuseTabService.clear();

      // 设置用户Token信息
      if (authResult && authResult.userId) {
        console.log('Valid auth result with userId:', authResult.userId);
        // 构建完整的认证信息对象，包含 SimpleGuard 所需的 token 和 ticket
        const userInfo = {
          id: authResult.userId,
          userId: authResult.userId,
          username: authResult.username,
          displayName: authResult.displayName || authResult.username,
          email: authResult.email || '',
          authTime: authResult.authTime,
          authType: 'passkey',
          // 关键：包含认证所需的 token 和 ticket
          token: authResult.token || authResult.congress || '',
          ticket: authResult.ticket || authResult.onlineTicket || '',
          // 其他可能需要的字段
          remeberMe: false,
          passwordSetType: authResult.passwordSetType || 'normal',
          authorities: authResult.authorities || []
        };

        console.log('Setting auth info:', userInfo);

        // 设置认证信息
        this.authnService.auth(userInfo);

        // 使用 navigate 方法进行跳转，它会处理 StartupService 的重新加载
        console.log('Navigating with auth result...');
        this.authnService.navigate(authResult);
        console.log('=== PASSKEY LOGIN SUCCESS ===');
      } else {
        console.error('Invalid auth result - missing userId:', authResult);
        throw new Error('认证成功但用户数据无效');
      }
    } catch (error: any) {
      console.error('=== PASSKEY LOGIN ERROR ===');
      console.error('Error type:', error.constructor.name);
      console.error('Error message:', error.message);
      console.error('Error stack:', error.stack);
      console.error('Full error object:', error);

      // 检查是否是没有注册 Passkey 的错误
      if (
        error.message &&
        (error.message.includes('PASSKEY_NOT_REGISTERED') ||
          error.message.includes('没有找到可用的凭据') ||
          error.message.includes('No credentials available') ||
          error.message.includes('用户未注册') ||
          error.message.includes('credential not found') ||
          error.message.includes('没有注册任何 Passkey') ||
          error.message.includes('No Passkeys registered') ||
          error.message.includes('还没有注册任何 Passkey'))
      ) {
        this.msg.warning('还未注册 Passkey，请注册 Passkey');
        console.log('=== PASSKEY LOGIN DEBUG END ===');
        return;
      }

      // 如果是 WebAuthn 相关错误，提供更详细的信息
      if (error.name) {
        console.error('WebAuthn error name:', error.name);
        switch (error.name) {
          case 'NotAllowedError':
            console.error('User cancelled the operation or timeout occurred');
            // 检查是否是因为没有可用凭据导致的取消
            this.msg.warning('Passkey 登录已取消。如果您还没有注册 Passkey，请先注册后再使用');
            break;
          case 'SecurityError':
            console.error('Security error - invalid domain or HTTPS required');
            this.msg.error('安全错误：请确保在 HTTPS 环境下使用 Passkey 功能');
            break;
          case 'NotSupportedError':
            console.error('Operation not supported by authenticator');
            this.msg.error('您的设备不支持 Passkey 功能');
            break;
          case 'InvalidStateError':
            console.error('Authenticator is in invalid state');
            this.msg.error('认证器状态异常，请重试');
            break;
          case 'ConstraintError':
            console.error('Constraint error in authenticator');
            this.msg.error('认证器约束错误，请重试');
            break;
          default:
            console.error('Unknown WebAuthn error');
            this.msg.error(`Passkey 登录失败：${error.message || '请重试或使用其他登录方式'}`);
        }
      } else {
        this.msg.error(`Passkey 登录失败：${error.message || '请重试或使用其他登录方式'}`);
      }
      console.log('=== PASSKEY LOGIN DEBUG END ===');
    } finally {
      this.loading = false;
      this.cdr.detectChanges();
      console.log('Login loading state reset');
    }
  }

  // 添加辅助方法
  private base64ToArrayBuffer(base64: string): ArrayBuffer {
    const binaryString = atob(base64.replace(/-/g, '+').replace(/_/g, '/'));
    const bytes = new Uint8Array(binaryString.length);
    for (let i = 0; i < binaryString.length; i++) {
      bytes[i] = binaryString.charCodeAt(i);
    }
    return bytes.buffer;
  }

  private arrayBufferToBase64(buffer: ArrayBuffer): string {
    const bytes = new Uint8Array(buffer);
    let binary = '';
    for (let i = 0; i < bytes.byteLength; i++) {
      binary += String.fromCharCode(bytes[i]);
    }
    return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=/g, '');
  }
}
