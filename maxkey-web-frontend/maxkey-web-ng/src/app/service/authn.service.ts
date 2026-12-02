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

import { Injectable, inject } from '@angular/core';
import { Router } from '@angular/router';
import { StartupService } from '@core';
import { ACLService } from '@delon/acl';
import { DA_SERVICE_TOKEN, ITokenService } from '@delon/auth';
import { SettingsService, _HttpClient, User } from '@delon/theme';
import * as CryptoJS from 'crypto-js';
import { CookieService } from 'ngx-cookie-service';

import { CONSTS } from '../shared/consts';
import { Oauth2ApproveService } from './oauth2-approve.service';

@Injectable({
  providedIn: 'root'
})
export class AuthnService {
  redirect_uri: string = '';

  private readonly router = inject(Router);
  private readonly settingsService = inject(SettingsService);
  private readonly cookieService = inject(CookieService);
  private readonly startupService = inject(StartupService);
  private readonly tokenService = inject<ITokenService>(DA_SERVICE_TOKEN);
  private readonly http = inject(_HttpClient);
  private readonly approvals = inject(Oauth2ApproveService);

  setRedirectUri(redirect_uri: string) {
    this.redirect_uri = CryptoJS.enc.Base64url.parse(redirect_uri).toString(CryptoJS.enc.Utf8);
    // 登录续接属于当前标签页，避免并行登录相互覆盖目标。
    sessionStorage.setItem(CONSTS.REDIRECT_URI, this.redirect_uri);
  }

  get(authParam: any) {
    return this.http.get('/login/get?_allow_anonymous=true', authParam);
  }

  produceOtp(authParam: any) {
    return this.http.get(`/login/sendotp/${authParam.mobile}?_allow_anonymous=true`, authParam);
  }

  login(authParam: any) {
    return this.http.post('/login/signin?_allow_anonymous=true', authParam);
  }

  sendTwoFactorCode(authParam: any) {
    return this.http.post(`/login/sendTwoFactorCode?_allow_anonymous=true`, authParam);
  }

  bindSocialsUser(authParam: any) {
    return this.http.post('/login/signin/bindusersocials?_allow_anonymous=true', authParam);
  }

  //退出
  logout() {
    // 退出后当前标签页不能被企业微信自动登录立即拉回；成功认证时再解除抑制。
    sessionStorage.setItem(CONSTS.WECOM_AUTO_SUPPRESSED, '1');
    this.cookieService.delete(CONSTS.CONGRESS, '/');
    this.cookieService.delete(CONSTS.ONLINE_TICKET, '/', this.getSubHostName());
    return this.http.get('/logout');
  }

  congress(authParam: any) {
    return this.http.post('/login/congress?_allow_anonymous=true', authParam);
  }

  getSubHostName(): string {
    let hostnames = window.location.hostname.split('.');
    let subHostName = window.location.hostname;
    if (hostnames.length >= 2 && !CONSTS.IP_V4_REGEXEXP.test(subHostName)) {
      subHostName = `${hostnames[hostnames.length - 2]}.${hostnames[hostnames.length - 1]}`;
    }
    return subHostName;
  }

  clear() {
    this.tokenService.clear();
    localStorage.setItem(CONSTS.REMEMBER, '');
  }

  clearUser() {
    let user: User = {};
    this.settingsService.setUser(user);
  }

  auth(authJwt: any) {
    let user: User = {
      name: `${authJwt.displayName}(${authJwt.username})`,
      displayName: authJwt.displayName,
      username: authJwt.username,
      userId: authJwt.id,
      avatar: './assets/img/avatar.svg',
      email: authJwt.email,
      passwordSetType: authJwt.passwordSetType
    };

    this.cookieService.set(CONSTS.CONGRESS, authJwt.token, { path: '/' });
    this.cookieService.set(CONSTS.ONLINE_TICKET, authJwt.ticket, { domain: this.getSubHostName(), path: '/' });

    if (authJwt.remeberMe) {
      localStorage.setItem(CONSTS.REMEMBER, authJwt.remeberMe);
    }
    this.settingsService.setUser(user);
    this.tokenService.set(authJwt);
    this.tokenService.get()?.expired;
    // 成功建立会话后恢复后续自动登录，会话过期时仍可在企业微信内自动重登。
    sessionStorage.removeItem(CONSTS.WECOM_AUTO_SUPPRESSED);
  }

  jwtAuth(authParam: any) {
    return this.http.get(`/login/jwt/trust?_allow_anonymous=true`, authParam);
  }
  setInst(inst: any, custom: boolean) {
    localStorage.setItem(
      CONSTS.INST,
      JSON.stringify({ custom: custom, id: inst.id, name: inst.name, title: inst.frontTitle, logo: inst.logo })
    );
  }

  getInst() {
    let strInst = `${localStorage.getItem(CONSTS.INST)}`;
    if (strInst == null || strInst === '') {
      return null;
    } else {
      return JSON.parse(strInst);
    }
  }

  initInst() {
    return this.http.get(`/inst/get?_allow_anonymous=true`);
  }

  setRoles(aclService: ACLService | null): string[] {
    let authorities: string[] = JSON.parse(localStorage.getItem(CONSTS.TOKEN) || '')?.authorities || [];
    if (aclService) {
      aclService.setRole(authorities);
    }
    return authorities;
  }

  hasRole(role: string): boolean {
    if (role) {
      let authorities: string[] = JSON.parse(localStorage.getItem(CONSTS.TOKEN) || '')?.authorities || [];
      for (let i = 0; i < authorities.length; i++) {
        if (role == authorities[i]) {
          return true;
        }
      }
    }
    return false;
  }

  /** 登录成功后恢复目标页面；外部授权回调可能没有先前的路由引用。 */
  navigate(authJwt: any, resumeWecomApproval = false) {
    // 重新获取 StartupService 内容，我们始终认为应用信息一般都会受当前用户授权范围而影响
    this.startupService.load().subscribe(() => {
      let url = this.tokenService.referrer?.url || '/';
      if (url.includes('/passport')) {
        url = '/';
      }

      const redirect = sessionStorage.getItem(CONSTS.REDIRECT_URI) ?? this.redirect_uri;
      sessionStorage.removeItem(CONSTS.REDIRECT_URI);
      this.redirect_uri = '';
      const navigateToTarget = () => {
        if (redirect) {
          location.assign(redirect);
        } else {
          this.router.navigateByUrl(url);
        }
      };

      const ticket = resumeWecomApproval ? this.approvalTicket(redirect || url) : null;
      if (!ticket) {
        navigateToTarget();
        return;
      }
      this.approvals.resume(ticket).subscribe({
        next: res => {
          if (res.code === 0 && typeof res.data === 'string') {
            const target = URL.parse(res.data, location.origin);
            if (target?.origin === location.origin && /\/(?:authz\/oauth\/v20|oauth2)\/authorize$/.test(target.pathname)) {
              location.assign(target.href);
              return;
            }
          }
          // 旧事务无法续接时由确认页显示明确的失效提示。
          navigateToTarget();
        },
        error: navigateToTarget
      });
    });
  }

  /** 只把本站旧确认页作为企微重登后的续接入口。 */
  private approvalTicket(target: string): string | null {
    const url = URL.parse(target, location.origin);
    if (url?.origin !== location.origin) return null;
    const route = url.hash ? URL.parse(url.hash.slice(1), location.origin) : url;
    return route?.pathname === '/authz/oauth2approve' ? route.searchParams.get('oauth_approval') : null;
  }
}
