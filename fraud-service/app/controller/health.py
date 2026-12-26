from fastapi import APIRouter, Request, Response, status

router = APIRouter()


@router.get("/health")
async def health(request: Request, response: Response) -> dict[str, str]:
    if request.app.state.is_healthy():
        return {"status": "UP"}
    response.status_code = status.HTTP_503_SERVICE_UNAVAILABLE
    return {"status": "DOWN"}
