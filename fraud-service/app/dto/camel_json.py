from pydantic import BaseModel, ConfigDict
from pydantic.alias_generators import to_camel


class CamelJson(BaseModel):
    """In JSON the names are in camelCase, as in the Java services."""

    model_config = ConfigDict(alias_generator=to_camel, validate_by_name=True)
