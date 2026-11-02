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

import { Injectable, Inject } from '@angular/core';
import { Router } from '@angular/router';
import { StartupService } from '@core';
import { DA_SERVICE_TOKEN, ITokenService } from '@delon/auth';
import { SettingsService, _HttpClient, User } from '@delon/theme';
import * as CryptoJS from 'crypto-js';
import { CookieService } from 'ngx-cookie-service';

import { CONSTS } from '../shared/consts';
import { knowHost } from '../shared/utils/knowhost';

@Injectable({
  providedIn: 'root'
})
export class AuthnService {
  redirect_uri: string = '';

  constructor(
    private router: Router,
    private settingsService: SettingsService,
    private cookieService: CookieService,
    private startupService: StartupService,
    @Inject(DA_SERVICE_TOKEN) private tokenService: ITokenService,
    private http: _HttpClient
  ) {}

  setRedirectUri(redirect_uri: string) {
    this.redirect_uri = CryptoJS.enc.Base64url.parse(redirect_uri).toString();
    localStorage.setItem('redirect_uri', this.redirect_uri);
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

  congress(authParam: any) {
    return this.http.post('/login/congress?_allow_anonymous=true', authParam);
  }

  trustAuth(authParam: any) {
    return this.http.get(`/login/trust?_allow_anonymous=true`, authParam);
  }

  logout() {
    return this.http.get('/logout');
  }

  clear() {
    this.tokenService.clear();
  }

  auth(authJwt: any) {
    let user: User = {
      name: `${authJwt.displayName}(${authJwt.username})`,
      displayName: authJwt.displayName,
      username: authJwt.username,
      userId: authJwt.id,
      avatar: './assets/img/avatar.svg',
      email: authJwt.email
    };
    this.settingsService.setUser(user);
    //console.log(authJwt);
    this.tokenService.set(authJwt);
    this.tokenService.get()?.expired;
  }

  setInst(inst: any, custom: boolean) {
    localStorage.setItem(
      CONSTS.INST,
      JSON.stringify({ custom: custom, id: inst.id, name: inst.name, title: inst.consoleTitle, logo: inst.logo })
    );
  }

  /** 读取机构显示配置；按当前入口重算品牌标志，兼容旧浏览器缓存中的自定义布局。 */
  getInst() {
    const strInst = localStorage.getItem(CONSTS.INST);
    if (!strInst) {
      return null;
    }
    try {
      const inst = JSON.parse(strInst);
      if (!inst || typeof inst !== 'object' || Array.isArray(inst)) return null;
      return { ...inst, custom: !knowHost() };
    } catch {
      // 损坏的展示缓存应重新加载，不能阻止管理员访问登录入口。
      localStorage.removeItem(CONSTS.INST);
      return null;
    }
  }

  initInst() {
    return this.http.get(`/inst/get?_allow_anonymous=true`);
  }

  navigate(authJwt: any) {
    // 重新获取 StartupService 内容，我们始终认为应用信息一般都会受当前用户授权范围而影响
    this.startupService.load().subscribe(() => {
      let url = this.tokenService.referrer!.url || '/';
      if (url.includes('/passport')) {
        url = '/';
      }
      if (this.redirect_uri != '') {
        url = this.redirect_uri;
        this.redirect_uri = '';
      }
      this.router.navigateByUrl(url);
    });
  }
}
