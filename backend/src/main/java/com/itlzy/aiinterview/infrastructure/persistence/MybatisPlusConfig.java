package com.itlzy.aiinterview.infrastructure.persistence;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** MyBatis-Plus 插件配置。
 *  @author 林子阳 */
@Configuration
public class MybatisPlusConfig {

    /** 分页插件，单页最大 50 条 */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor(){
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        PaginationInnerInterceptor pagination = new PaginationInnerInterceptor(DbType.MYSQL);
        pagination.setMaxLimit(50L);   // maxLimit=50（03 D2：拒绝静默钳制，越界必须显式报错）
        interceptor.addInnerInterceptor(pagination);
        return interceptor;
    }
}
