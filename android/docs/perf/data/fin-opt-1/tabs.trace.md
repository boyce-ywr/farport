trace window: 5368 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      31.7     0.39     1.40
input                                                    81      14.1     0.17     0.30
VRI[MainActivity]                                        81      13.9     0.17     0.30
traversal                                                80      12.1     0.15     1.02
draw-VRI[MainActivity]                                   80      11.6     0.14     1.01
AndroidOwner:onTouch                                     98       9.7     0.10     0.33
Record View#draw()                                       80       8.2     0.10     0.96
AndroidOwner:draw                                        79       6.7     0.08     0.90
animation                                                79       5.1     0.06     0.21
postAndWait                                              80       2.9     0.04     0.08
Choreographer#scheduleVsyncLocked                        82       0.9     0.01     0.02
AndroidOwner:measureAndLayout                            16       0.8     0.05     0.09
deliverInputEvent src=0x# eventTimeNano=# id=0xdf4a2      1       0.5     0.46     0.46
ViewPostImeInputStage id=0xdf4a25ff                       1       0.4     0.41     0.41
Choreographer#onVsync                                    81       0.3     0.00     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xe5b04      1       0.3     0.28     0.28
deliverInputEvent src=0x# eventTimeNano=# id=0xfbbd6      1       0.3     0.27     0.27
deliverInputEvent src=0x# eventTimeNano=# id=0xebf1f      1       0.3     0.27     0.27
deliverInputEvent src=0x# eventTimeNano=# id=0xc#dac      1       0.3     0.26     0.26
ViewPostImeInputStage id=0xe5b04f5c                       1       0.3     0.25     0.25
deliverInputEvent src=0x# eventTimeNano=# id=0xefd#f      1       0.3     0.25     0.25
ViewPostImeInputStage id=0xfbbd63e2                       1       0.2     0.25     0.25
ViewPostImeInputStage id=0xebf1f#                         1       0.2     0.24     0.24
ViewPostImeInputStage id=0xc#dac0                         1       0.2     0.24     0.24
Compose:onPositionedCallbacks                            16       0.2     0.01     0.03
deliverInputEvent src=0x# eventTimeNano=# id=0xf64fe      1       0.2     0.23     0.23
ViewPostImeInputStage id=0xefd#f2                         1       0.2     0.23     0.23
deliverInputEvent src=0x# eventTimeNano=# id=0xc#e5       1       0.2     0.23     0.23
deliverInputEvent src=0x# eventTimeNano=# id=0xc#c4c      1       0.2     0.23     0.23
deliverInputEvent src=0x# eventTimeNano=# id=0xc#c47      1       0.2     0.21     0.21
deliverInputEvent src=0x# eventTimeNano=# id=0xe3ddc      1       0.2     0.21     0.21
ViewPostImeInputStage id=0xc#e5                           1       0.2     0.20     0.20
ViewPostImeInputStage id=0xc#c4cd                         1       0.2     0.20     0.20
deliverInputEvent src=0x# eventTimeNano=# id=0xe#c9       1       0.2     0.20     0.20
ViewPostImeInputStage id=0xf64fe1a9                       1       0.2     0.20     0.20
ViewPostImeInputStage id=0xc#c47                          1       0.2     0.19     0.19
deliverInputEvent src=0x# eventTimeNano=# id=0xfff0a      1       0.2     0.19     0.19
ViewPostImeInputStage id=0xe3ddc9cd                       1       0.2     0.19     0.19
ViewPostImeInputStage id=0xe#c9                           1       0.2     0.18     0.18
deliverInputEvent src=0x# eventTimeNano=# id=0xfca#       1       0.2     0.18     0.18

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               80     471.7     5.90    27.58
Drawing  0.00  0.00 #.00 #.00                            79     465.7     5.90    27.50
eglSwapBuffersWithDamageKHR                              79     417.0     5.28    26.79
egl::Surface::swapWithDamage                             79     416.5     5.27    26.79
WindowSurfaceVk::swapImpl                                79     416.2     5.27    26.79
WindowSurfaceVk::present                                 79     416.0     5.27    26.78
QueuePresentKHR                                          79     412.5     5.22    26.67
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    288      17.8     0.06     0.34
flush commands                                           79      17.3     0.22     0.52
~GraphicBuffer                                           79      14.6     0.18     0.31
freeBuffer                                               79      14.5     0.18     0.31
flush layers                                             65      13.6     0.21     0.39
queueBuffer                                             158       9.3     0.06     0.16
PathStencilCoverOp                                      288       6.2     0.02     0.08
Renderer::flushRenderPassCommands                       288       4.9     0.02     0.08
RenderPassCommandBufferHelper::flushToPrimary           288       4.6     0.02     0.08
ContextVk::flushAndSubmitCommands                       288       4.5     0.02     0.10
drawLayer [AndroidEdgeEffectOverscrollEffect] #.0 x      65       4.2     0.06     0.10
SecondaryCommandBuffer::executeCommands                 432       3.9     0.01     0.07
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    288       3.9     0.01     0.06
FillRectOp                                             1036       3.8     0.00     0.04
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          79       3.5     0.04     0.06
acquireNextBufferLocked - VRI[MainActivity]#0(f:0,a:     79       3.1     0.04     0.05
CircularRRectOp                                         994       2.1     0.00     0.04
AtlasTextOp                                             620       2.0     0.00     0.02
DrawAtlasPathOp                                         636       1.7     0.00     0.02
reportMetricsWithPresentTime                             79       1.7     0.02     1.02
syncFrameState                                           80       1.5     0.02     0.06
GetPhysicalDeviceSurfaceCapabilitiesKHR                 237       1.4     0.01     0.01
prepareTree                                              80       1.3     0.02     0.06
CommandQueue::submitCommands                            288       1.2     0.00     0.02
importBuffer                                             79       1.2     0.02     0.02
GetPhysicalDeviceSurfaceCapabilities2KHR                237       1.2     0.01     0.01
CircleOp                                                504       1.2     0.00     0.25
FramebufferVk::clear                                    369       1.1     0.00     0.05
Acquire Swap Image Before Swap                           79       1.1     0.01     0.09
Clear                                                   288       1.1     0.00     0.05
query                                                  1825       1.0     0.00     0.01
Renderer::flushOutsideRPCommands                        144       1.0     0.01     0.05
AcquireNextImageKHR                                      79       1.0     0.01     0.09
