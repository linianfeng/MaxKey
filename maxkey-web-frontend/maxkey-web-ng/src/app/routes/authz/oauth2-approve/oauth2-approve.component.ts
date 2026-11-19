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

import { ChangeDetectorRef, Component, OnInit, inject } from '@angular/core';
import { FormGroup } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';

import { OAuth2ApprovalDetails, Oauth2ApproveService } from '../../../service/oauth2-approve.service';
import { SHARED_IMPORTS } from '../../../shared/shared-imports';
@Component({
  selector: 'app-oauth2-approve',
  templateUrl: './oauth2-approve.component.html',
  imports: [...SHARED_IMPORTS],
  styleUrls: ['./oauth2-approve.component.less']
})
export class Oauth2ApproveComponent implements OnInit {
  private readonly oauth2ApproveService = inject(Oauth2ApproveService);
  private readonly route = inject(ActivatedRoute);
  private readonly cdr = inject(ChangeDetectorRef);
  private readonly ticket = this.route.snapshot.queryParamMap.get('oauth_approval');

  /** 只有收到当前事务的详情后才展示确认表单。 */
  details: OAuth2ApprovalDetails | null = null;
  /** 防止双击期间发出第二次提交。 */
  submitting = false;
  /** 当前页面的错误信息。 */
  error = '';
  /** 手工确认时是否允许访问个人信息。 */
  approved = true;
  readonly formGroup = new FormGroup({});

  /** 验证事务后按应用配置决定是否自动提交。 */
  ngOnInit(): void {
    if (!this.ticket) {
      this.showExpired();
      return;
    }
    this.oauth2ApproveService.get(encodeURIComponent(this.ticket)).subscribe({
      next: res => {
        if (res.code !== 0 || !res.data?.clientId) {
          this.showExpired();
          return;
        }
        const details: OAuth2ApprovalDetails = res.data;
        this.details = details;
        this.cdr.markForCheck();
        if (details.approval_prompt === 'auto') {
          this.onSubmit();
        }
      },
      error: () => this.showExpired()
    });
  }

  /** 将用户的同意提交给当前事务。 */
  onSubmit(): void {
    if (!this.ticket || !this.details || this.submitting) return;
    this.submitting = true;
    this.oauth2ApproveService.approval(this.ticket, this.approved).subscribe({
      next: res => {
        if (res.code === 0 && typeof res.data === 'string' && res.data) {
          window.location.assign(res.data);
          return;
        }
        this.showExpired();
      },
      error: () => this.showExpired()
    });
  }

  /** 保留拒绝并关闭授权页的交互。 */
  onDeny(): void {
    window.close();
  }

  /** 失效事务停止自动提交，也不再显示手工提交按钮。 */
  private showExpired(): void {
    this.details = null;
    this.submitting = false;
    this.error = '授权请求已失效，请返回应用重新发起登录。';
    this.cdr.markForCheck();
  }
}
