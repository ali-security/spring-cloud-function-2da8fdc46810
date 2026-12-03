/*
 * Copyright 2026-2026 the original author or authors.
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
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import org.junit.Before;
import org.junit.Test;

import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cloud.function.context.FunctionCatalog;
import org.springframework.cloud.function.json.JsonMapper;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.messaging.Message;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.support.GenericMessage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

public class CollectionLimitTests {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withConfiguration(AutoConfigurations.of(
				ContextFunctionCatalogAutoConfiguration.class, JacksonAutoConfiguration.class));

	private static String array(int size) {
		return IntStream.range(0, size).mapToObj(i -> "\"v" + i + "\"").collect(Collectors.joining(",", "[", "]"));
	}

	private static <T> T read(JsonMapper mapper, String json, Class<T> type) {
		return mapper.fromJson(json, type);
	}

	private static Throwable rejectionOf(Throwable thrown) {
		assertThat(thrown).hasRootCauseInstanceOf(JsonMappingException.class);
		return NestedExceptionUtils.getRootCause(thrown);
	}

	@Before
	public void before() {
		System.clearProperty("spring.cloud.function.definition");
	}

	@Test
	public void requestedCollectionTypeIsPreserved() {
		this.runner.run(context -> {
			JsonMapper mapper = context.getBean(JsonMapper.class);
			String json = "[\"b\",\"a\",\"c\",\"a\"]";
			assertThat(mapper.<Object>fromJson(json, new ParameterizedTypeReference<Set<String>>() { }.getType()))
				.isInstanceOf(Set.class).isEqualTo(new HashSet<>(Arrays.asList("a", "b", "c")));
			Collection<String> linkedHashSet = mapper.fromJson(json,
					new ParameterizedTypeReference<LinkedHashSet<String>>() { }.getType());
			assertThat(linkedHashSet).isInstanceOf(LinkedHashSet.class).containsExactly("b", "a", "c");
			Collection<String> sortedSet = mapper.fromJson(json,
					new ParameterizedTypeReference<SortedSet<String>>() { }.getType());
			assertThat(sortedSet).isInstanceOf(TreeSet.class).containsExactly("a", "b", "c");
			assertThat(mapper.<Object>fromJson(json, new ParameterizedTypeReference<LinkedList<String>>() { }.getType()))
				.isInstanceOf(LinkedList.class);
			assertThat(mapper.<Object>fromJson(json, new ParameterizedTypeReference<ArrayDeque<String>>() { }.getType()))
				.isInstanceOf(ArrayDeque.class);
			assertThat(mapper.<Object>fromJson(json, new ParameterizedTypeReference<Collection<String>>() { }.getType()))
				.isInstanceOf(Collection.class);
		});
	}

	@Test
	public void setPropertyOfPojoIsDeserialized() {
		this.runner.run(context -> {
			JsonMapper mapper = context.getBean(JsonMapper.class);
			Holder holder = read(mapper, "{\"names\":[\"a\",\"b\",\"a\"],\"empty\":[],\"list\":[\"x\"]}", Holder.class);
			assertThat(holder.names).containsExactlyInAnyOrder("a", "b");
			assertThat(holder.empty).isEmpty();
			assertThat(holder.list).containsExactly("x");
		});
	}

	@Test
	public void defaultLimitIsEnforcedWithJacksonException() {
		this.runner.run(context -> {
			JsonMapper mapper = context.getBean(JsonMapper.class);
			List<String> result = mapper.fromJson(array(1000),
					new ParameterizedTypeReference<List<String>>() { }.getType());
			assertThat(result).hasSize(1000);
			assertThat(rejectionOf(catchThrowable(
					() -> mapper.fromJson(array(1001), new ParameterizedTypeReference<List<String>>() { }.getType()))))
				.hasMessageContaining("1000")
				.hasMessageContaining("spring.cloud.function.json.max-collection-size");
			rejectionOf(catchThrowable(
					() -> mapper.fromJson(array(1001), new ParameterizedTypeReference<Set<String>>() { }.getType())));
			rejectionOf(catchThrowable(
					() -> mapper.fromJson(array(1001).getBytes(), new ParameterizedTypeReference<List<String>>() { }.getType())));
		});
	}

	@Test
	public void limitIsConfigurable() {
		this.runner.withPropertyValues("spring.cloud.function.json.max-collection-size=3").run(context -> {
			JsonMapper mapper = context.getBean(JsonMapper.class);
			List<String> result = mapper.fromJson(array(3),
					new ParameterizedTypeReference<List<String>>() { }.getType());
			assertThat(result).hasSize(3);
			assertThat(rejectionOf(catchThrowable(
					() -> mapper.fromJson(array(4), new ParameterizedTypeReference<List<String>>() { }.getType()))))
				.hasMessageContaining("limit of 3");
		});
		this.runner.withPropertyValues("spring.cloud.function.json.max-collection-size=5000").run(context -> {
			JsonMapper mapper = context.getBean(JsonMapper.class);
			List<String> result = mapper.fromJson(array(4000),
					new ParameterizedTypeReference<List<String>>() { }.getType());
			assertThat(result).hasSize(4000);
		});
	}

	@Test
	public void limitCanBeDisabled() {
		this.runner.withPropertyValues("spring.cloud.function.json.max-collection-size=0").run(context -> {
			JsonMapper mapper = context.getBean(JsonMapper.class);
			List<String> result = mapper.fromJson(array(2500),
					new ParameterizedTypeReference<List<String>>() { }.getType());
			assertThat(result).hasSize(2500);
		});
	}

	@Test
	public void everyCollectionHasItsOwnLimitAndNestedValuesAreNotCountedAgainstTheOuterOne() {
		this.runner.withPropertyValues("spring.cloud.function.json.max-collection-size=2").run(context -> {
			JsonMapper mapper = context.getBean(JsonMapper.class);
			// two elements, each holding deeper structures with their own (small) collections
			List<List<Map<String, Object>>> result = mapper.fromJson(
					"[[{\"a\":{\"b\":[1,2]}},{\"c\":\"d\"}],[{\"e\":null},{\"f\":{\"g\":{}}}]]",
					new ParameterizedTypeReference<List<List<Map<String, Object>>>>() { }.getType());
			assertThat(result).hasSize(2);
			assertThat(result.get(0)).hasSize(2);
			assertThat(result.get(1)).hasSize(2);
			rejectionOf(catchThrowable(() -> mapper.fromJson("[[1,2,3]]",
					new ParameterizedTypeReference<List<List<Integer>>>() { }.getType())));
			rejectionOf(catchThrowable(() -> mapper.fromJson("[{\"a\":1},{\"b\":2},{\"c\":3}]",
					new ParameterizedTypeReference<List<Map<String, Object>>>() { }.getType())));
		});
	}

	@Test
	public void skippedValuesOfElementsAreNotCountedAgainstTheCollection() {
		this.runner.withPropertyValues("spring.cloud.function.json.max-collection-size=2").run(context -> {
			JsonMapper mapper = context.getBean(JsonMapper.class);
			List<Item> result = mapper.fromJson(
					"[{\"name\":\"a\",\"extra\":[1,2,3,4,5]},{\"extra\":{\"x\":[1,2,3]},\"name\":\"b\"}]",
					new ParameterizedTypeReference<List<Item>>() { }.getType());
			assertThat(result).hasSize(2);
			assertThat(result.get(0).name).isEqualTo("a");
			assertThat(result.get(1).name).isEqualTo("b");
			rejectionOf(catchThrowable(() -> mapper.fromJson(
					"[{\"name\":\"a\",\"extra\":[1]},{\"name\":\"b\"},{\"name\":\"c\"}]",
					new ParameterizedTypeReference<List<Item>>() { }.getType())));
		});
	}

	@Test
	public void nullElementsAreKept() {
		this.runner.run(context -> {
			JsonMapper mapper = context.getBean(JsonMapper.class);
			List<String> result = mapper.fromJson("[\"a\",null,\"b\"]",
					new ParameterizedTypeReference<List<String>>() { }.getType());
			assertThat(result).containsExactly("a", null, "b");
		});
	}

	@Test
	public void customDeserializerOfTheUserMapperIsPreserved() {
		this.runner.withBean(ObjectMapper.class, () -> new ObjectMapper().registerModule(new SimpleModule()
			.addDeserializer(Marked.class, new JsonDeserializer<Marked>() {
				@Override
				public Marked deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
					return new Marked("custom-" + p.getText());
				}
			}))).run(context -> {
				JsonMapper mapper = context.getBean(JsonMapper.class);
				List<Marked> result = mapper.fromJson("[\"x\",\"y\"]",
						new ParameterizedTypeReference<List<Marked>>() { }.getType());
				assertThat(result).hasSize(2);
				assertThat(result.get(0).value).isEqualTo("custom-x");
				assertThat(result.get(1).value).isEqualTo("custom-y");
				rejectionOf(catchThrowable(() -> mapper.fromJson(array(1001),
						new ParameterizedTypeReference<List<Marked>>() { }.getType())));
			});
	}

	@Test
	public void limitIsNotImposedOnTheApplicationObjectMapper() {
		this.runner.withBean(ObjectMapper.class, ObjectMapper::new).run(context -> {
			JsonMapper mapper = context.getBean(JsonMapper.class);
			rejectionOf(catchThrowable(() -> mapper.fromJson(array(1001),
					new ParameterizedTypeReference<List<String>>() { }.getType())));
			ObjectMapper applicationMapper = context.getBean(ObjectMapper.class);
			assertThat(applicationMapper.readValue(array(1001), List.class)).hasSize(1001);
		});
	}

	@Test
	public void laterChangesToTheApplicationObjectMapperAreStillApplied() {
		this.runner.withBean(ObjectMapper.class, ObjectMapper::new).run(context -> {
			JsonMapper mapper = context.getBean(JsonMapper.class);
			context.getBean(ObjectMapper.class).configure(MapperFeature.ACCEPT_CASE_INSENSITIVE_PROPERTIES, true);
			List<Item> result = mapper.fromJson("[{\"NAME\":\"a\"}]",
					new ParameterizedTypeReference<List<Item>>() { }.getType());
			assertThat(result).hasSize(1);
			assertThat(result.get(0).name).isEqualTo("a");
		});
	}

	@Test
	public void inboundMessageWithOversizedJsonArrayIsRejected() {
		try (ConfigurableApplicationContext context = new SpringApplicationBuilder(SizeFunctionConfiguration.class)
				.run("--spring.main.lazy-initialization=true")) {
			FunctionCatalog catalog = context.getBean(FunctionCatalog.class);
			Function<Message<String>, Integer> function = catalog.lookup("size");
			assertThat(function.apply(new GenericMessage<>(array(1000)))).isEqualTo(1000);
			assertThatThrownBy(() -> function.apply(new GenericMessage<>(array(1001))))
				.isInstanceOf(MessageConversionException.class);
		}
	}

	@EnableAutoConfiguration
	@Configuration
	public static class SizeFunctionConfiguration {

		@Bean
		public Function<List<String>, Integer> size() {
			return List::size;
		}

	}

	public static class Holder {

		/**
		 * Collection that is filled from a JSON array.
		 */
		public Set<String> names;

		/**
		 * Collection that is left empty.
		 */
		public Set<String> empty;

		/**
		 * List that is filled from a JSON array.
		 */
		public List<String> list;

	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public static class Item {

		/**
		 * Name of the item.
		 */
		public String name;

	}

	public static class Marked {

		final String value;

		Marked(String value) {
			this.value = value;
		}

	}

}
