/*
 * Copyright 2016-2021 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.springframework.cloud.function.context.config;

import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.SerializableString;
import com.fasterxml.jackson.core.util.JsonParserDelegate;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.DeserializationConfig;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.deser.BeanDeserializerModifier;
import com.fasterxml.jackson.databind.deser.std.DelegatingDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.type.CollectionType;
import com.fasterxml.jackson.databind.type.TypeFactory;
import com.google.gson.Gson;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.function.context.FunctionCatalog;
import org.springframework.cloud.function.context.FunctionProperties;
import org.springframework.cloud.function.context.FunctionRegistry;
import org.springframework.cloud.function.context.catalog.BeanFactoryAwareFunctionRegistry;
import org.springframework.cloud.function.context.catalog.FunctionInspector;
import org.springframework.cloud.function.json.GsonMapper;
import org.springframework.cloud.function.json.JacksonMapper;
import org.springframework.cloud.function.json.JsonMapper;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.ComponentScan.Filter;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.expression.BeanFactoryResolver;
import org.springframework.core.convert.converter.GenericConverter;
import org.springframework.core.convert.support.ConfigurableConversionService;
import org.springframework.messaging.converter.ByteArrayMessageConverter;
import org.springframework.messaging.converter.CompositeMessageConverter;
import org.springframework.messaging.converter.MessageConverter;
import org.springframework.messaging.converter.StringMessageConverter;
import org.springframework.util.ClassUtils;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;


/**
 * @author Dave Syer
 * @author Mark Fisher
 * @author Oleg Zhurakousky
 * @author Artem Bilan
 * @author Anshul Mehra
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnMissingBean(FunctionCatalog.class)
@EnableConfigurationProperties(FunctionProperties.class)
public class ContextFunctionCatalogAutoConfiguration {

	static final String PREFERRED_MAPPER_PROPERTY = "spring.http.converters.preferred-json-mapper";

	/**
	 * Name of the property that sets the maximum number of elements of a JSON array that the
	 * default Jackson mapper deserializes into a collection (a value of zero or less disables the limit).
	 */
	static final String MAX_COLLECTION_SIZE_PROPERTY = FunctionProperties.PREFIX + ".json.max-collection-size";

	static final int DEFAULT_MAX_COLLECTION_SIZE = 1000;

	@Bean
	public FunctionRegistry functionCatalog(List<MessageConverter> messageConverters, JsonMapper jsonMapper, ConfigurableApplicationContext context) {
		ConfigurableConversionService conversionService = (ConfigurableConversionService) context.getBeanFactory().getConversionService();
		Map<String, GenericConverter> converters = context.getBeansOfType(GenericConverter.class);
		for (GenericConverter converter : converters.values()) {
			conversionService.addConverter(converter);
		}

		CompositeMessageConverter messageConverter = null;
		List<MessageConverter> mcList = new ArrayList<>();

		if (!CollectionUtils.isEmpty(messageConverters)) {
			for (MessageConverter mc : messageConverters) {
				if (mc instanceof CompositeMessageConverter) {
					mcList.addAll(((CompositeMessageConverter) mc).getConverters());
				}
				else {
					mcList.add(mc);
				}
			}
		}

//		mcList = mcList.stream()
//				.filter(c -> isConverterEligible(c))
//				.map(converter -> {
//					return converter instanceof AbstractMessageConverter
//							? NegotiatingMessageConverterWrapper.wrap((AbstractMessageConverter) converter)
//									: converter;
//				})
//				.collect(Collectors.toList());
//		mcList.add(NegotiatingMessageConverterWrapper.wrap(new JsonMessageConverter(jsonMapper)));
//		mcList.add(NegotiatingMessageConverterWrapper.wrap(new ByteArrayMessageConverter()));
//		mcList.add(NegotiatingMessageConverterWrapper.wrap(new StringMessageConverter()));

		mcList = mcList.stream()
				.filter(c -> isConverterEligible(c))
				.collect(Collectors.toList());
		mcList.add(new JsonMessageConverter(jsonMapper));
		mcList.add(new ByteArrayMessageConverter());
		mcList.add(new StringMessageConverter());

		if (!CollectionUtils.isEmpty(mcList)) {
			messageConverter = new CompositeMessageConverter(mcList);
		}

		return new BeanFactoryAwareFunctionRegistry(conversionService, messageConverter);
	}

	@Bean(RoutingFunction.FUNCTION_NAME)
	RoutingFunction functionRouter(FunctionCatalog functionCatalog, FunctionInspector functionInspector,
			FunctionProperties functionProperties, BeanFactory beanFactory) {

		return new RoutingFunction(functionCatalog, functionProperties, functionInspector, new BeanFactoryResolver(beanFactory));
	}

	private boolean isConverterEligible(Object messageConverter) {
		String messageConverterName = messageConverter.getClass().getName();
		if (messageConverterName.startsWith("org.springframework.cloud.")) {
			return true;
		}
		else if (!messageConverterName.startsWith("org.springframework.")) {
			return true;
		}
		return false;
	}

	@Configuration(proxyBeanMethods = false)
	@ComponentScan(basePackages = "${spring.cloud.function.scan.packages:functions}", //
			includeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE,
					classes = { Supplier.class, Function.class, Consumer.class }))
	@ConditionalOnProperty(prefix = "spring.cloud.function.scan", name = "enabled", havingValue = "true",
			matchIfMissing = true)
	protected static class PlainFunctionScanConfiguration {

	}

	@Configuration(proxyBeanMethods = false)
	public static class JsonMapperConfiguration {
		@Bean
		public JsonMapper jsonMapper(ApplicationContext context) {
			String preferredMapper = context.getEnvironment().getProperty(PREFERRED_MAPPER_PROPERTY);
			if (StringUtils.hasText(preferredMapper)) {
				if ("gson".equals(preferredMapper) && ClassUtils.isPresent("com.google.gson.Gson", null)) {
					return gson(context);
				}
				else if ("jackson".equals(preferredMapper) && ClassUtils.isPresent("com.fasterxml.jackson.databind.ObjectMapper", null)) {
					return jackson(context);
				}
			}
			else {
				if (ClassUtils.isPresent("com.fasterxml.jackson.databind.ObjectMapper", null)) {
					return jackson(context);
				}
				else if (ClassUtils.isPresent("com.google.gson.Gson", null)) {
					return gson(context);
				}
			}
			throw new IllegalStateException("Failed to configure JsonMapper. Neither jackson nor gson are present on the claspath");
		}

		private JsonMapper gson(ApplicationContext context) {
			Gson gson;
			try {
				gson = context.getBean(Gson.class);
			}
			catch (Exception e) {
				gson = new Gson();
			}
			return new GsonMapper(gson);
		}

		private JsonMapper jackson(ApplicationContext context) {
			ObjectMapper mapper;
			try {
				mapper = context.getBean(ObjectMapper.class);
			}
			catch (Exception e) {
				mapper = new ObjectMapper();
			}
			int maxCollectionSize = context.getEnvironment().getProperty(MAX_COLLECTION_SIZE_PROPERTY, Integer.class,
					DEFAULT_MAX_COLLECTION_SIZE);
			if (maxCollectionSize > 0) {
				return new CollectionLimitingJacksonMapper(mapper, maxCollectionSize);
			}
			return new JacksonMapper(mapper);
		}
	}

	/**
	 * {@link JacksonMapper} that rejects JSON arrays with more elements than the configured maximum
	 * when they are deserialized into a collection. The {@link ObjectMapper} stays shared with the
	 * application (changes made to it later are still visible here), while the limit only applies to
	 * the conversions of this mapper: it is passed to the {@link LimitedCollectionDeserializer}s as an
	 * attribute of the reads made by this mapper.
	 */
	static class CollectionLimitingJacksonMapper extends JacksonMapper {

		private final ObjectMapper mapper;

		private final int maxCollectionSize;

		CollectionLimitingJacksonMapper(ObjectMapper mapper, int maxCollectionSize) {
			super(mapper.registerModule(new CollectionLimitModule()));
			this.mapper = mapper;
			this.maxCollectionSize = maxCollectionSize;
		}

		@Override
		public <T> T fromJson(Object json, Type type) {
			T convertedValue = null;
			JavaType constructType = TypeFactory.defaultInstance().constructType(type);
			ObjectReader reader = this.mapper.readerFor(constructType)
					.withAttribute(MAX_COLLECTION_SIZE_PROPERTY, this.maxCollectionSize);

			try {
				if (json instanceof String) {
					convertedValue = reader.readValue((String) json);
				}
				else if (json instanceof byte[]) {
					convertedValue = reader.readValue((byte[]) json);
				}
				else if (json instanceof Reader) {
					convertedValue = reader.readValue((Reader) json);
				}
			}
			catch (Exception e) {
				throw new IllegalStateException("Failed to convert. Possible bug as the conversion probably shouldn't have been attampted here", e);
			}
			return convertedValue;
		}

	}

	/**
	 * Wraps the deserializer that Jackson selected for a collection type (so the requested
	 * collection type and any custom deserializer are preserved) and rejects JSON arrays with more
	 * elements than the maximum passed by {@link CollectionLimitingJacksonMapper}.
	 */
	static class LimitedCollectionDeserializer extends DelegatingDeserializer {

		LimitedCollectionDeserializer(JsonDeserializer<?> delegate) {
			super(delegate);
		}

		@Override
		protected JsonDeserializer<?> newDelegatingInstance(JsonDeserializer<?> newDelegatee) {
			return new LimitedCollectionDeserializer(newDelegatee);
		}

		@Override
		public Object deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
			return getDelegatee().deserialize(limited(p, ctxt), ctxt);
		}

		@Override
		@SuppressWarnings("unchecked")
		public Object deserialize(JsonParser p, DeserializationContext ctxt, Object intoValue)
				throws IOException {
			return ((JsonDeserializer<Object>) getDelegatee()).deserialize(limited(p, ctxt), ctxt, intoValue);
		}

		private JsonParser limited(JsonParser p, DeserializationContext ctxt) {
			Object maxItems = ctxt.getAttribute(MAX_COLLECTION_SIZE_PROPERTY);
			return maxItems instanceof Integer && (Integer) maxItems > 0 && p.currentToken() == JsonToken.START_ARRAY
					? new ItemCountingParser(p, (Integer) maxItems) : p;
		}

	}

	/**
	 * Counts the elements of the array the parser is positioned at, without buffering them.
	 * Every method that advances the parser goes through {@link #nextToken()}, so that no
	 * token escapes the count.
	 */
	private static final class ItemCountingParser extends JsonParserDelegate {

		private final int maxItems;

		private int depth = 1;

		private int count;

		ItemCountingParser(JsonParser delegate, int maxItems) {
			super(delegate);
			this.maxItems = maxItems;
		}

		@Override
		public JsonToken nextToken() throws IOException {
			return track(super.nextToken());
		}

		@Override
		public JsonToken nextValue() throws IOException {
			JsonToken token = nextToken();
			return (token == JsonToken.FIELD_NAME) ? nextToken() : token;
		}

		@Override
		public String nextFieldName() throws IOException {
			return (nextToken() == JsonToken.FIELD_NAME) ? getCurrentName() : null;
		}

		@Override
		public boolean nextFieldName(SerializableString str) throws IOException {
			return (nextToken() == JsonToken.FIELD_NAME) && str.getValue().equals(getCurrentName());
		}

		@Override
		public String nextTextValue() throws IOException {
			return (nextToken() == JsonToken.VALUE_STRING) ? getText() : null;
		}

		@Override
		public int nextIntValue(int defaultValue) throws IOException {
			return (nextToken() == JsonToken.VALUE_NUMBER_INT) ? getIntValue() : defaultValue;
		}

		@Override
		public long nextLongValue(long defaultValue) throws IOException {
			return (nextToken() == JsonToken.VALUE_NUMBER_INT) ? getLongValue() : defaultValue;
		}

		@Override
		public Boolean nextBooleanValue() throws IOException {
			JsonToken token = nextToken();
			if (token == JsonToken.VALUE_TRUE) {
				return Boolean.TRUE;
			}
			if (token == JsonToken.VALUE_FALSE) {
				return Boolean.FALSE;
			}
			return null;
		}

		@Override
		public JsonParser skipChildren() throws IOException {
			JsonToken token = currentToken();
			if (token != null && token.isStructStart()) {
				super.skipChildren();
				this.depth--;
			}
			return this;
		}

		private JsonToken track(JsonToken token) throws JsonMappingException {
			if (token == null || token == JsonToken.FIELD_NAME) {
				return token;
			}
			if (token.isStructEnd()) {
				this.depth--;
				return token;
			}
			if (this.depth == 1 && ++this.count > this.maxItems) {
				throw JsonMappingException.from(this.delegate,
						"Collection size exceeds the limit of " + this.maxItems + " elements (configurable with '"
								+ MAX_COLLECTION_SIZE_PROPERTY + "')");
			}
			if (token.isStructStart()) {
				this.depth++;
			}
			return token;
		}

	}

	static class CollectionLimitModule extends SimpleModule {

		@Override
		public void setupModule(SetupContext context) {
			super.setupModule(context);
			context.addBeanDeserializerModifier(new BeanDeserializerModifier() {
				@Override
				public JsonDeserializer<?> modifyCollectionDeserializer(DeserializationConfig config,
						CollectionType type, BeanDescription beanDesc, JsonDeserializer<?> deserializer) {
					return new LimitedCollectionDeserializer(deserializer);
				}
			});
		}

	}
}
