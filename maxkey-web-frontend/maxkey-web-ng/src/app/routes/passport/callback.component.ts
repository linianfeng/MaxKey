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

import { ChangeDetectorRef, Component, OnInit, ViewContainerRef, inject } from '@angular/core';
import { ActivatedRoute, Router } from '@angular/router';
import { ReuseTabService } from '@delon/abc/reuse-tab';
import { DA_SERVICE_TOKEN, ITokenService } from '@delon/auth';
import { NzModalService } from 'ng-zorro-antd/modal';

import { SocialsProviderBindUserComponent } from './socials-provider-bind-user/socials-provider-bind-user.component';
import { AuthnService } from '../../service/authn.service';
import { SocialsProviderService } from '../../service/socials-provider.service';
import { CONSTS } from '../../shared/consts';

@Component({
  selector: 'app-callback',
  template: `
    <section style="max-width:520px;margin:80px auto;padding:24px;text-align:center" aria-live="polite">
      <h2>{{ error ? '登录未完成' : '正在验证企业微信身份' }}</h2>
      <p>{{ error || '请稍候，请勿刷新此页面。' }}</p>
      @if (error) {
        <button type="button" (click)="returnToLogin()">返回登录页重新授权</button>
      }
    </section>
  `
})
/** 承接第三方授权回调，区分登录与账号关联并显示明确处理结果。 */
export class CallbackComponent implements OnInit {
  /** 当前回调使用的身份提供者。 */
  provider = '';
  /** 回调失败时展示具体提示，避免空白页面。 */
  error = '';

  private readonly viewContainerRef = inject(ViewContainerRef);
  private readonly modalService = inject(NzModalService);
  private readonly router = inject(Router);
  private readonly socialsProviderService = inject(SocialsProviderService);
  private readonly authnService = inject(AuthnService);
  private readonly reuseTabService = inject(ReuseTabService, { optional: true });
  private readonly route = inject(ActivatedRoute);
  private readonly tokenService = inject<ITokenService>(DA_SERVICE_TOKEN);
  private readonly cdr = inject(ChangeDetectorRef);

  /** 企业微信始终完成服务端身份解析，其他提供者根据持久化令牌区分登录和关联。 */
  ngOnInit(): void {
    this.provider = this.route.snapshot.params['provider'];
    // 外部授权会重新加载页面，内存中的 settingsService.user 不能代表原登录状态。
    // 企业微信的目标账号由 ERP 唯一来源决定，不能被浏览器残留的其他账号令牌改成手工关联。
    if (this.provider === 'workweixin' || !this.tokenService.get()?.token) {
      this.socialsProviderService.callback(this.provider, this.route.snapshot.queryParams).subscribe({
        next: res => {
          if (res.code === 0) {
            // 清空路由复用信息
            this.reuseTabService?.clear();
            // 设置用户Token信息
            this.authnService.auth(res.data);
            this.authnService.navigate({}, this.provider === 'workweixin');
            return;
          } else if (res.code === 102) {
            //绑定用户
            this.openBindUser(res.message);
            return;
          }
          this.showError(res.message || '企业微信授权未完成，请返回登录页重新发起授权。');
        },
        error: () => {
          this.showError('登录请求失败，请返回登录页重新授权。');
        }
      });
    } else {
      this.socialsProviderService.bind(this.provider, this.route.snapshot.queryParams).subscribe({
        next: res => {
          if (res.code === 0) {
            this.router.navigateByUrl('/config/socialsassociate');
          } else {
            this.showError(res.message || '账号关联未完成，请重新发起关联。');
          }
        },
        error: () => {
          this.showError('账号关联请求失败，请重新登录后重试。');
        }
      });
    }
  }

  /** 异步回调也主动更新视图，兼容无 Zone 的 Angular 运行环境。 */
  private showError(message: string): void {
    this.error = message;
    this.cdr.detectChanges();
  }

  /** 打开首次关联窗口，取消后返回登录页，避免停留在一次性授权码地址。 */
  openBindUser(socialUserId: string): void {
    const modal = this.modalService.create({
      nzContent: SocialsProviderBindUserComponent,
      nzViewContainerRef: this.viewContainerRef,
      nzData: {
        socialUserId: socialUserId,
        provider: this.provider
      },
      nzMaskClosable: false
    });
    // Return a result when closed
    modal.afterClose.subscribe(result => {
      if (!result?.refresh) {
        this.returnToLogin();
      }
    });
  }

  /** 离开已使用的授权码页面，并显式要求登录页不要再次自动跳转。 */
  returnToLogin(): void {
    this.router.navigate(['/passport/login'], {
      queryParams: { [CONSTS.WECOM_AUTO]: '0' },
      replaceUrl: true
    });
  }
}
