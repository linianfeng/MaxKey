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
 

package org.dromara.maxkey.synchronizer;

import java.util.HashMap;

import org.dromara.maxkey.crypto.password.PasswordReciprocal;
import org.dromara.maxkey.entity.Synchronizers;
import org.dromara.maxkey.persistence.service.SynchronizersService;
import org.dromara.maxkey.web.WebContext;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class SynchronizerJob  implements Job {
    static final Logger logger = LoggerFactory.getLogger(SynchronizerJob.class);

    public static class JOBSTATUS{
        public static final int STOP = 0;
        public static final int RUNNING = 1;
        public static final int FINISHED = 2;
    }
    
    SynchronizersService synchronizersService;
    
    private static HashMap<String,Integer> jobStatus = new HashMap<>();

    /** 从持久化配置加载任务，并在调用同步服务前解密其凭据。 */
    @Override
    public void execute(JobExecutionContext context){
        Synchronizers synchronizer = readSynchronizer(context);
        if(jobStatus.get(synchronizer.getId()) ==null ) {
            //init
            jobStatus.put(synchronizer.getId(),  JOBSTATUS.STOP) ;
        }else if(jobStatus.get(synchronizer.getId())== JOBSTATUS.RUNNING) {
            logger.info("SynchronizerJob is in running . " );
            return;
        }
        
        logger.debug("SynchronizerJob is running ... " );
        jobStatus.put(synchronizer.getId(),  JOBSTATUS.RUNNING) ;
        try {
            
            logger.debug("synchronizer : {}" , synchronizer.getName()+"("+synchronizer.getId()+"_"+synchronizer.getSourceType()+")");
            logger.debug("synchronizer service : {}" , synchronizer.getService());
            logger.debug("synchronizer Scheduler : {}" , synchronizer.getScheduler());
            // 定时入口直接读取数据库，与管理端手动同步一样，仅在执行时使用明文凭据。
            String credentials = synchronizer.getCredentials();
            if (credentials != null && !credentials.isBlank()) {
                synchronizer.setCredentials(PasswordReciprocal.getInstance().decoder(credentials));
            }
            ISynchronizerService service = (ISynchronizerService)WebContext.getBean(synchronizer.getService());
            service.setSynchronizer(synchronizer);
            service.sync();
            jobStatus.put(synchronizer.getId(),   JOBSTATUS.FINISHED);
            logger.info("Synchronizer job {} completed", synchronizer.getId());
        }catch(Exception e) {
            logger.error("Synchronizer job {} failed", synchronizer.getId(), e);
            jobStatus.put(synchronizer.getId(),  JOBSTATUS.STOP);
        }
        logger.debug("SynchronizerJob is finished . " );
    }
    
    
    public Synchronizers readSynchronizer(JobExecutionContext context) {
        Synchronizers jobSynchronizer = (Synchronizers)context.getMergedJobDataMap().get("synchronizer");
        if(synchronizersService == null) {
            synchronizersService = WebContext.getBean("synchronizersService",SynchronizersService.class);
        }
        //read synchronizer by id from database
        Synchronizers synchronizer = synchronizersService.get(jobSynchronizer.getId());
        logger.trace("Loaded synchronizer job {}", synchronizer.getId());
        return synchronizer;
    }
    

}
