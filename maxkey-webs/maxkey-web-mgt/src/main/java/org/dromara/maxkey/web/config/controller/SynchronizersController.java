/*
 * Copyright [2021] [MaxKey of copyright http://www.maxkey.top]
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


package org.dromara.maxkey.web.config.controller;

import org.apache.commons.lang3.StringUtils;
import org.dromara.maxkey.authn.annotation.CurrentUser;
import org.dromara.maxkey.authn.erp.ErpAuthenticationException;
import org.dromara.maxkey.crypto.password.PasswordReciprocal;
import org.dromara.maxkey.persistence.service.SynchronizersService;
import org.dromara.maxkey.synchronizer.ISynchronizerService;
import org.dromara.maxkey.synchronizer.workweixin.WecomErpDirectoryService;
import org.dromara.maxkey.entity.Connectors;
import org.dromara.maxkey.entity.Message;
import org.dromara.maxkey.entity.Synchronizers;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.dromara.maxkey.util.StrUtils;
import org.dromara.maxkey.web.WebContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping(value = {"/config/synchronizers"})
public class SynchronizersController {
    static final Logger logger = LoggerFactory.getLogger(SynchronizersController.class);

    @Autowired
    SynchronizersService synchronizersService;

    @Autowired
    WecomErpDirectoryService wecomDirectory;

    @RequestMapping(value = {"/fetch"}, produces = {MediaType.APPLICATION_JSON_VALUE})
    @ResponseBody
    public Message<?> fetch(Synchronizers synchronizers, @CurrentUser UserInfo currentUser) {
        logger.debug("fetch {}", synchronizers);
        synchronizers.setInstId(currentUser.getInstId());
        return new Message<>(
                synchronizersService.fetchPageResults(synchronizers));
    }

    @RequestMapping(value = {"/get/{id}"}, produces = {MediaType.APPLICATION_JSON_VALUE})
    public Message<?> get(@PathVariable String id, @CurrentUser UserInfo currentUser) {
        Synchronizers synchronizers = synchronizersService.get(id,currentUser.getInstId());
        synchronizers.setCredentials(PasswordReciprocal.getInstance().decoder(synchronizers.getCredentials()));
        return new Message<>(synchronizers);
    }

    @ResponseBody
    @RequestMapping(value = {"/add"}, produces = {MediaType.APPLICATION_JSON_VALUE})
    public Message<?> add(@RequestBody Synchronizers synchronizers, @CurrentUser UserInfo currentUser) {
        logger.debug("-add  : {}", synchronizers);
        synchronizers.setInstId(currentUser.getInstId());
        if (StringUtils.isNotBlank(synchronizers.getCredentials())) {
            synchronizers.setCredentials(PasswordReciprocal.getInstance().encode(synchronizers.getCredentials()));
        }
        if (synchronizersService.insert(synchronizers)) {
            return new Message<Synchronizers>(Message.SUCCESS);
        } else {
            return new Message<Synchronizers>(Message.FAIL);
        }
    }

    @ResponseBody
    @RequestMapping(value = {"/update"}, produces = {MediaType.APPLICATION_JSON_VALUE})
    public Message<?> update(@RequestBody Synchronizers synchronizers, @CurrentUser UserInfo currentUser) {
        logger.debug("-update  : {}", synchronizers);
        synchronizers.setInstId(currentUser.getInstId());
        synchronizers.setCredentials(PasswordReciprocal.getInstance().encode(synchronizers.getCredentials()));
        if (synchronizersService.update(synchronizers)) {
            return new Message<Synchronizers>(Message.SUCCESS);
        } else {
            return new Message<Synchronizers>(Message.FAIL);
        }
    }

    @ResponseBody
    @RequestMapping(value = {"/delete"}, produces = {MediaType.APPLICATION_JSON_VALUE})
    public Message<?> delete(@RequestParam List<String> ids, @CurrentUser UserInfo currentUser) {
        logger.debug("-delete  ids : {} ", ids);
        if (synchronizersService.deleteBatch(ids,currentUser.getInstId())) {
            return new Message<Connectors>(Message.SUCCESS);
        } else {
            return new Message<Connectors>(Message.FAIL);
        }
    }

    /**
     * 只读核对当前机构企业微信任务的存量用户。暂停任务也可核对，不读取企微凭据。
     * @param id 同步任务 ID。
     * @param cursor 上一页返回的游标。
     * @param limit 单页记录数。
     * @param currentUser 当前管理用户，用于限制机构。
     * @return 本页核对结果或受控错误。
     */
    @GetMapping("/reconcile-wecom/{id}")
    public Message<?> reconcileWecom(@PathVariable String id, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit, @CurrentUser UserInfo currentUser) {
        if (limit < 1 || limit > 100 || (cursor != null && cursor.length() > 45)) {
            return new Message<>(Message.ERROR, "对账参数无效");
        }
        try {
            Synchronizers job = synchronizersService.get(id, currentUser.getInstId());
            return new Message<>(wecomDirectory.reconcile(job, cursor, limit));
        } catch (ErpAuthenticationException ex) {
            return new Message<>(Message.ERROR, ex.getCode());
        }
    }

    /** 执行已启用的同步任务；入口先检查状态，暂停任务不能通过手动请求执行。 */
    @ResponseBody
    @RequestMapping(value = {"/synchr"})
    public Message<?> synchr(@RequestParam String id, @CurrentUser UserInfo currentUser) {
        logger.debug("-sync ids : {}", id);

        List<String> ids = StrUtils.string2List(id, ",");
        try {
            for (String sysId : ids) {
                Synchronizers synchronizer = synchronizersService.get(sysId,currentUser.getInstId());
                if (synchronizer == null || !"1".equals(synchronizer.getStatus())) {
                    return new Message<>(Message.ERROR, "同步任务未启用或不存在");
                }
                synchronizer.setCredentials(PasswordReciprocal.getInstance().decoder(synchronizer.getCredentials()));
                logger.debug("synchronizer {}", synchronizer);
                ISynchronizerService synchronizerService = WebContext.getBean(synchronizer.getService(), ISynchronizerService.class);
                if (synchronizerService != null) {
                    synchronizerService.setSynchronizer(synchronizer);
                    synchronizerService.sync();
                } else {
                    logger.info("synchronizer {} not exist .", synchronizer.getService());
                }
            }
        } catch (Exception e) {
            logger.error("synchronizer Exception ", e);
            return new Message<Synchronizers>(Message.FAIL);

        }
        return new Message<Synchronizers>(Message.SUCCESS);
    }

}
