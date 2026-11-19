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

import { HttpClient } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { Observable } from 'rxjs';

import { BaseService } from './base.service';
import { Message } from '../entity/Message';

/** 确认页所需的应用信息，由服务端按当前授权事务返回。 */
export interface OAuth2ApprovalDetails {
  clientId: string;
  appName: string;
  iconBase64: string;
  approval_prompt: string;
}

@Injectable({
  providedIn: 'root'
})
export class Oauth2ApproveService extends BaseService<OAuth2ApprovalDetails> {
  constructor(private _httpClient: HttpClient) {
    super(_httpClient, '/authz/oauth/v20/approval_confirm');
  }

  /** 同意一次指定的授权事务。 */
  approval(ticket: string, approved: boolean): Observable<Message<string>> {
    return this.http.post<Message<string>>('/authz/oauth/v20/authorize/approval', null, {
      params: { oauth_approval: ticket, user_oauth_approval: approved }
    });
  }

  /** 企微回调后请求服务端重新发起原授权。 */
  resume(ticket: string): Observable<Message<string>> {
    return this.http.post<Message<string>>(`${this.server.urls.base}/resume`, null, {
      params: { oauth_approval: ticket }
    });
  }
}
