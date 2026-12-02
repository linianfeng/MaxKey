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

import { Component, ChangeDetectorRef, Input, OnInit, inject } from '@angular/core';
import { FormBuilder, FormGroup, Validators } from '@angular/forms';
import { Router } from '@angular/router';
import { I18NService } from '@core';
import { ReuseTabService } from '@delon/abc/reuse-tab';
import { ALAIN_I18N_TOKEN } from '@delon/theme';
import { NzMessageService } from 'ng-zorro-antd/message';
import { NZ_MODAL_DATA, NzModalRef } from 'ng-zorro-antd/modal';
import { finalize } from 'rxjs/operators';

import { AuthnService } from '../../../service/authn.service';
import { SocialsProviderService } from '../../../service/socials-provider.service';
import { CONSTS } from '../../../shared/consts';
import { SHARED_IMPORTS } from '../../../shared/shared-imports';

@Component({
  selector: 'app-socials-provider-binduser',
  templateUrl: './socials-provider-bind-user.component.html',
  styles: [
    `
      nz-form-item {
        width: 100%;
      }
    `
  ],
  imports: [...SHARED_IMPORTS],
  styleUrls: ['./socials-provider-bind-user.component.less']
})
/** 首次社交登录的集团账号关联窗口，提供已登录账号关联和短信验证入口。 */
export class SocialsProviderBindUserComponent implements OnInit {
  /** 待关联的第三方用户标识，由认证回调传入。 */
  @Input() socialUserId?: string;
  /** 当前身份提供者。 */
  @Input() provider?: string;
  loading = false;
  count = 0;
  formGroup: FormGroup = new FormGroup({});
  interval$: any;
  private readonly modalRef = inject(NzModalRef);
  private readonly fb = inject(FormBuilder);
  private readonly authnService = inject(AuthnService);
  private readonly msg = inject(NzMessageService);
  private readonly socialsProviderService = inject(SocialsProviderService);
  private readonly i18n = inject<I18NService>(ALAIN_I18N_TOKEN);
  // 登录布局不提供标签页复用服务，关联窗口不能强制依赖后台布局的服务。
  private readonly reuseTabService = inject(ReuseTabService, { optional: true });
  private readonly cdr = inject(ChangeDetectorRef);
  private readonly router = inject(Router);
  private readonly modalData = inject<{ socialUserId?: string; provider?: string }>(NZ_MODAL_DATA, { optional: true });

  /** 使用弹窗注入的数据初始化关联表单，nzData 不会自动设置 @Input。 */
  ngOnInit(): void {
    this.socialUserId = this.modalData?.socialUserId ?? this.socialUserId;
    this.provider = this.modalData?.provider ?? this.provider;
    this.formGroup = this.fb.group({
      telephone: [null, [Validators.required]],
      verificationCode: [null, [Validators.required]]
    });
  }

  /** 取消本次关联，不保留已经使用的一次性授权码。 */
  onClose(e: MouseEvent): void {
    e.preventDefault();
    this.modalRef.destroy({ refresh: false });
  }

  /** 验证短信凭据，关联成功后保存登录会话并离开弹窗。 */
  onSubmit(e: MouseEvent): void {
    //表单验证
    if (this.formGroup.valid) {
      let request = {
        username: this.socialUserId,
        mobile: this.formGroup.get('telephone')?.value,
        code: this.formGroup.get('verificationCode')?.value,
        authType: this.provider
      };
      this.authnService.bindSocialsUser(request).subscribe(res => {
        if (res.code === 0) {
          // 清空路由复用信息
          this.reuseTabService?.clear();
          // 设置用户Token信息
          this.authnService.auth(res.data);
          this.modalRef.destroy({ refresh: true });
          this.authnService.navigate({});
        } else {
          this.msg.error(`绑定失败`);
        }
      });
    } else {
      Object.values(this.formGroup.controls).forEach(control => {
        if (control.invalid) {
          control.markAsDirty();
          control.updateValueAndValidity({ onlySelf: true });
        }
      });
    }

    e.preventDefault();
  }

  /** 向已登记手机号发送验证码，只有发送成功才开始重发倒计时。 */
  sendOtpCode(): void {
    if (this.formGroup.get('telephone')?.invalid) {
      this.formGroup.get('telephone')?.markAsDirty();
      return;
    }
    this.loading = true;
    this.authnService
      .produceOtp({ mobile: this.formGroup.get('telephone')?.value })
      .pipe(
        finalize(() => {
          this.loading = false;
          this.cdr.detectChanges();
        })
      )
      .subscribe({
        next: res => {
          if (res.code !== 0) {
            this.msg.error(`发送失败`);
          } else {
            this.msg.success(`发送成功`);
            this.count = 59;
            this.interval$ = setInterval(() => {
              this.count -= 1;
              if (this.count <= 0) {
                clearInterval(this.interval$);
              }
              this.cdr.detectChanges();
            }, 1000);
          }
        },
        error: () => {
          this.msg.error('验证码发送失败，请使用集团账号登录后关联。');
        }
      });
  }

  /** 先验证集团账号，再在已登录的关联页面绑定企业微信，避免依赖短信通道。 */
  loginWithGroupAccount(): void {
    // 使用当前 HTML base 路径，兼容根路径部署及其他组织配置的自定义前端前缀。
    const frontendPath = new URL(document.baseURI, window.location.href).pathname.replace(/\/$/, '');
    sessionStorage.setItem(CONSTS.REDIRECT_URI, `${window.location.origin}${frontendPath}/#/config/socialsassociate`);
    // 用户明确选择账号密码，登录页不能再次自动跳回企业微信授权。
    this.modalRef.destroy({ refresh: false });
    this.router.navigate(['/passport/login'], {
      queryParams: { [CONSTS.WECOM_AUTO]: '0' },
      replaceUrl: true
    });
  }
}
