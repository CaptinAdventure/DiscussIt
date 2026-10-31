package com.discussit.media;

import com.discussit.common.messaging.Topology;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClient;

import javax.sql.DataSource;
import java.net.http.HttpClient;

@Configuration
class MediaConfig {

    @Bean
    MessageConverter messageConverter(ObjectMapper objectMapper) {
        Jackson2JsonMessageConverter converter = new Jackson2JsonMessageConverter(objectMapper);
        converter.setAlwaysConvertToInferredType(true);
        return converter;
    }

    @Bean
    DirectExchange mediaInternalExchange() {
        return new DirectExchange(Topology.MEDIA_INTERNAL_EXCHANGE);
    }

    @Bean
    Queue mediaCommandQueue() {
        return QueueBuilder.durable(Topology.MEDIA_COMMAND_QUEUE).build();
    }

    @Bean
    Binding mediaCommandBinding(Queue mediaCommandQueue, DirectExchange mediaInternalExchange) {
        return BindingBuilder.bind(mediaCommandQueue).to(mediaInternalExchange).with(Topology.MEDIA_COMMAND_KEY);
    }

    @Bean
    Queue mediaInvalidationQueue() {
        return QueueBuilder.durable(Topology.MEDIA_INVALIDATION_QUEUE).build();
    }

    @Bean
    Binding mediaInvalidationBinding(Queue mediaInvalidationQueue, DirectExchange mediaInternalExchange) {
        return BindingBuilder.bind(mediaInvalidationQueue).to(mediaInternalExchange)
                .with(Topology.MEDIA_INVALIDATION_KEY);
    }

    @Bean
    @ConfigurationProperties("spring.datasource")
    DataSourceProperties mediaAclDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean
    @Primary
    @ConfigurationProperties("spring.datasource.hikari")
    HikariDataSource dataSource(DataSourceProperties mediaAclDataSourceProperties) {
        HikariDataSource dataSource = mediaAclDataSourceProperties.initializeDataSourceBuilder()
                .type(HikariDataSource.class).build();
        dataSource.setReadOnly(true);
        return dataSource;
    }

    @Bean("mediaWriterDataSource")
    @ConfigurationProperties("discussit.media.writer.datasource.hikari")
    HikariDataSource mediaWriterDataSource(
            @Value("${discussit.media.writer.datasource.url:${spring.datasource.url}}") String url,
            @Value("${discussit.media.writer.datasource.username:${spring.datasource.username}}") String username,
            @Value("${discussit.media.writer.datasource.password:${spring.datasource.password}}") String password,
            @Value("${discussit.media.writer.datasource.driver-class-name:org.postgresql.Driver}") String driver) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(url);
        dataSource.setUsername(username);
        dataSource.setPassword(password);
        dataSource.setDriverClassName(driver);
        dataSource.setReadOnly(false);
        return dataSource;
    }

    @Bean
    JdbcTemplate jdbcTemplate(DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean("mediaWriterJdbc")
    JdbcTemplate mediaWriterJdbc(@Qualifier("mediaWriterDataSource") DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean("mediaWriterTransactionManager")
    PlatformTransactionManager mediaWriterTransactionManager(
            @Qualifier("mediaWriterDataSource") DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }

    @Bean(initMethod = "migrate")
    Flyway mediaFlyway(@Qualifier("mediaWriterDataSource") DataSource dataSource) {
        return Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/media-migration")
                .schemas("discussit_media")
                .defaultSchema("discussit_media")
                .table("flyway_schema_history")
                .createSchemas(false)
                .load();
    }

    @Bean
    RestClient.Builder restClientBuilder(StreamingServerProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .build();
        org.springframework.http.client.JdkClientHttpRequestFactory requestFactory =
                new org.springframework.http.client.JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());
        return RestClient.builder()
                .requestFactory(requestFactory);
    }
}
