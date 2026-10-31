/*
 * Copyright [2020] [MaxKey of copyright http://www.maxkey.top]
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
 

package org.dromara.maxkey.authn.support.socialsignon.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Date;
import java.util.List;

import org.dromara.maxkey.constants.ConstsDatabase;
import org.dromara.maxkey.authn.erp.ErpAuthenticationException;
import org.dromara.maxkey.entity.SocialsAssociate;
import org.dromara.maxkey.web.WebContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import jakarta.transaction.Transactional;

public class JdbcSocialsAssociateService   implements SocialsAssociateService{
    private static final Logger _logger = LoggerFactory.getLogger(JdbcSocialsAssociateService.class);
    
    private static final String DEFAULT_DEFAULT_INSERT_STATEMENT = "insert into  mxk_socials_associate(id, userid , username , provider , socialuserid , accesstoken , socialuserinfo , exattribute , instid)values( ? , ? , ? , ? , ?, ? , ? , ?, ?)";
    
    private static final String DEFAULT_DEFAULT_INSERT_STATEMENT_ORACLE = "insert into  mxk_socials_associate(id, userid , username , provider , socialuserid , accesstoken , socialuserinfo , exattribute , instid)values( ? , ? , ? , ? , ?, ? , ? , ?, ?)";

    private static final String DEFAULT_DEFAULT_SIGNON_SELECT_STATEMENT = "select id, userid , username , provider , socialuserid , accesstoken , socialuserinfo , exattribute , createddate , updateddate , instid from mxk_socials_associate where provider = ?  and socialuserid = ? and instId = ?";

    private static final String DEFAULT_DEFAULT_BIND_SELECT_STATEMENT = "select id, userid , username , provider , socialuserid , accesstoken , socialuserinfo , exattribute , createddate , updateddate , instid from mxk_socials_associate where userid = ?" ;
    
    private static final String DEFAULT_DEFAULT_DELETE_STATEMENT = "delete from  mxk_socials_associate where  userid = ? and provider = ?";
    
    private static final String DEFAULT_DEFAULT_UPDATE_STATEMENT= "update mxk_socials_associate  set accesstoken  = ? , socialuserinfo = ? , exattribute = ? ,updateddate = ?  where id = ?";

    private final JdbcTemplate jdbcTemplate;
    private final boolean wecomAutoBindEnabled;
    
    /**
     * 创建兼容既有非托管关联规则的持久化服务。
     * @param jdbcTemplate 主身份库访问。
     */
    public JdbcSocialsAssociateService(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, false);
    }

    /**
     * 创建带企业微信托管策略的持久化服务。
     * @param jdbcTemplate 主身份库访问。
     * @param wecomAutoBindEnabled 是否禁止通过旧入口手工改绑托管企业身份。
     */
    public JdbcSocialsAssociateService(JdbcTemplate jdbcTemplate, boolean wecomAutoBindEnabled) {
        this.jdbcTemplate = jdbcTemplate;
        this.wecomAutoBindEnabled = wecomAutoBindEnabled;
    }

    @Override
    public boolean insert(SocialsAssociate socialsAssociate) {
        socialsAssociate.setId(socialsAssociate.generateId());
        jdbcTemplate.update(
                WebContext.compare(ConstsDatabase.ORACLE)?
                        DEFAULT_DEFAULT_INSERT_STATEMENT_ORACLE:DEFAULT_DEFAULT_INSERT_STATEMENT, 
                new Object[] { 
                    socialsAssociate.getId(),
                    socialsAssociate.getUserId(),
                    socialsAssociate.getUsername(),
                    socialsAssociate.getProvider(),
                    socialsAssociate.getSocialUserId(),
                    socialsAssociate.getAccessToken(),
                    socialsAssociate.getSocialUserInfo(),
                    socialsAssociate.getExAttribute(),
                    socialsAssociate.getInstId()
                    },
                new int[] {
                        Types.VARCHAR, Types.VARCHAR,Types.VARCHAR,Types.VARCHAR, 
                        Types.VARCHAR,Types.VARCHAR, Types.VARCHAR,Types.VARCHAR,
                        Types.VARCHAR
                });
        return true;
    }

    @Override
    public boolean delete(SocialsAssociate socialsAssociate) {
        jdbcTemplate.update(DEFAULT_DEFAULT_DELETE_STATEMENT, 
                new Object[] { 
                    socialsAssociate.getUserId(),
                    socialsAssociate.getProvider()
                    },
                new int[] {Types.VARCHAR, Types.VARCHAR});
        return true;
    }

    @Override
    public SocialsAssociate get(SocialsAssociate socialsAssociate) {
        List<SocialsAssociate> listsocialsAssociate=jdbcTemplate.query(
                DEFAULT_DEFAULT_SIGNON_SELECT_STATEMENT,
                new SocialsAssociateRowMapper(),
                socialsAssociate.getProvider(),
                socialsAssociate.getSocialUserId(),
                socialsAssociate.getInstId());
        _logger.debug("list socialsAssociate "+listsocialsAssociate);
        return (listsocialsAssociate.size()>0)?listsocialsAssociate.get(0):null;
    }
    
    @Override
    public List<SocialsAssociate> query(
            SocialsAssociate socialsAssociate) {
        List<SocialsAssociate> listsocialsAssociate=jdbcTemplate.query(
                    DEFAULT_DEFAULT_BIND_SELECT_STATEMENT,
                    new SocialsAssociateRowMapper(),
                    socialsAssociate.getUserId());
        _logger.debug("query bind  SocialSignOnUser "+listsocialsAssociate);
        return listsocialsAssociate;
    }


    @Override
    public boolean update(SocialsAssociate socialsAssociate) {
        jdbcTemplate.update(DEFAULT_DEFAULT_UPDATE_STATEMENT, 
                new Object[] {
                        socialsAssociate.getAccessToken(),
                        socialsAssociate.getSocialUserInfo(),
                        socialsAssociate.getExAttribute(),
                        new Date(),
                        socialsAssociate.getId()
                },
                new int[] {Types.VARCHAR, Types.VARCHAR,Types.VARCHAR, Types.TIMESTAMP,Types.VARCHAR });
        return false;
    }
    
    private final class SocialsAssociateRowMapper  implements RowMapper<SocialsAssociate> {
        @Override
        public SocialsAssociate mapRow(ResultSet rs, int rowNum)
                throws SQLException {
            SocialsAssociate socialsAssociate=new SocialsAssociate();
            socialsAssociate.setId(rs.getString(1));
            socialsAssociate.setUserId(rs.getString(2));
            socialsAssociate.setUsername(rs.getString(3));
            socialsAssociate.setProvider(rs.getString(4));
            socialsAssociate.setSocialUserId(rs.getString(5));
            socialsAssociate.setAccessToken(rs.getString(6));
            socialsAssociate.setSocialUserInfo(rs.getString(7));
            socialsAssociate.setExAttribute(rs.getString(8));
            socialsAssociate.setCreatedDate(rs.getTimestamp(9));
            socialsAssociate.setUpdatedDate(rs.getTimestamp(10));
            socialsAssociate.setInstId(rs.getString(11));
            return socialsAssociate;
        }
    }

    /**
     * 手工关联普通第三方账号；托管企业身份只能由验证过 OAuth 的自动入口写入。
     * @param socialsAssociate 已通过原入口授权的手工关联请求。
     * @return 是否完成关联。
     */
    @Override
    @Transactional
    public boolean associate(SocialsAssociate socialsAssociate) {
        // 旧登录绑定接口也调用此入口，必须在删除旧记录前阻止任意客户端 UserId 改绑。
        if (wecomAutoBindEnabled && "workweixin".equalsIgnoreCase(socialsAssociate.getProvider())) {
            throw new ErpAuthenticationException("NOT_ALLOWED");
        }
        this.delete(socialsAssociate);
        this.insert(socialsAssociate);
        return true;
    }
    
}



